package io.pdof.app.vm

import android.content.Context
import android.os.SystemClock
import android.util.Log
import io.pdof.app.Prefs
import io.pdof.app.vnc.ClipboardBridge
import io.pdof.app.vnc.Viewer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * The single owner of the running VM. The service calls [start]/[stop]; the UI
 * only reads the flows, so the desktop keeps running with the screen off.
 */
object Vm {
    private const val TAG = "PdofVm"
    private const val MAX_RESTARTS = 3
    private const val RESTART_WINDOW_MS = 10 * 60 * 1000L

    private val _state = MutableStateFlow<VmState>(VmState.Idle)
    val state: StateFlow<VmState> = _state.asStateFlow()

    private val _console = MutableStateFlow("")
    val console: StateFlow<String> = _console.asStateFlow()

    private val _bootStage = MutableStateFlow("")
    val bootStage: StateFlow<String> = _bootStage.asStateFlow()

    private val _hostChecks = MutableStateFlow<List<HostCheckResult>?>(null)
    val hostChecks: StateFlow<List<HostCheckResult>?> = _hostChecks.asStateFlow()

    private val _usedMb = MutableStateFlow(0L)
    val usedMb: StateFlow<Long> = _usedMb.asStateFlow()

    private val _bootMs = MutableStateFlow(0L)
    val bootMs: StateFlow<Long> = _bootMs.asStateFlow()

    private var current: Supervisor? = null
    private var scope: CoroutineScope? = null
    private var monitor: Job? = null
    private var restarts = 0
    private var lastRestartAt = 0L
    private var startedAt = 0L

    val isActive: Boolean
        get() = current != null || _state.value.isBusy

    fun vmDir(context: Context): File = File(context.filesDir, "vm")

    fun rootImage(context: Context): File = File(context.filesDir, UmlCommand.ROOT_IMAGE)

    /** Runs the host check and returns true when every check passed. */
    fun checkHost(context: Context): List<HostCheckResult> {
        val results = HostCheck.run(context, vmDir(context))
        _hostChecks.value = results
        return results
    }

    fun start(context: Context, prefs: Prefs, scope: CoroutineScope) {
        if (_state.value.isBusy || current != null) {
            Log.i(TAG, "start ignored, state ${_state.value}")
            return
        }
        this.scope = scope
        _console.value = ""
        _state.value = VmState.Preparing("host check")

        val checks = _hostChecks.value ?: checkHost(context)
        val failed = checks.firstOrNull { !it.ok }
        if (failed != null) {
            _state.value = VmState.Error(
                "Host check failed: ${failed.name}",
                failed.detail,
            )
            return
        }

        val image = rootImage(context)
        if (!image.isFile) {
            _state.value = VmState.Error(
                "Root filesystem missing",
                "Download pdof-root.ext4 in Setup before starting",
            )
            return
        }
        image.setReadable(true, true)
        image.setWritable(true, true)

        val pageSize = android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE)
        val shared = prefs.sharedDir(context)
        File(shared).mkdirs()
        File(shared, "logs").mkdirs()

        _state.value = VmState.Preparing("launching the kernel")
        val launch = UmlCommand.build(
            nativeLibDir = File(context.applicationInfo.nativeLibraryDir),
            filesDir = context.filesDir,
            config = UmlConfig(
                pageSize = pageSize,
                ramMb = prefs.ramMb,
                cpus = prefs.cpus,
                dpi = prefs.dpi,
                hostfsRoot = if (prefs.shareDownloads) shared else null,
            ),
        )

        val sup = Supervisor(context, prefs, launch)
        current = sup
        startedAt = SystemClock.elapsedRealtime()

        sup.start(
            onStage = { stage ->
                _bootStage.value = stage
                if (_state.value is VmState.Preparing || _state.value is VmState.Booting) {
                    _state.value = if (stage == "desktop ready") {
                        VmState.Running
                    } else {
                        VmState.Booting(stage)
                    }
                }
                if (stage == "desktop ready") {
                    onDesktopReady(context, prefs, launch)
                }
            },
            onExit = { exit ->
                current = null
                monitor?.cancel()
                Viewer.stop()
                val message = exitMessage(exit)
                _state.value = if (exit.userStop) VmState.Idle else VmState.Error("VM exited", message)
                if (!exit.userStop && prefs.autoRestart && exit.code != 0 && exit.code != Supervisor.EXIT_MISSING_BINARIES) {
                    scheduleRestart(context, prefs)
                }
            },
        )

        monitor = scope.launch {
            while (current === sup) {
                _console.value = sup.consoleText
                _usedMb.value = VmMemory.usedMb()
                _bootMs.value = if (sup.reachedDesktop) {
                    SystemClock.elapsedRealtime() - startedAt
                } else {
                    0
                }
                delay(500)
            }
            _console.value = sup.consoleText
        }
    }

    private fun onDesktopReady(context: Context, prefs: Prefs, launch: UmlLaunch) {
        _bootMs.value = SystemClock.elapsedRealtime() - startedAt
        restarts = 0
        val fps = prefs.maxFps
        Viewer.start(launch.vncSocket.absolutePath, fps)
        ClipboardBridge.onGuestText = { text ->
            if (prefs.clipboardSync) {
                copyToAndroidClipboard(context, text)
            }
        }
    }

    private fun copyToAndroidClipboard(context: Context, text: String) {
        try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("guest", text))
        } catch (e: Exception) {
            Log.w(TAG, "clipboard write failed", e)
        }
    }

    private fun scheduleRestart(context: Context, prefs: Prefs) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastRestartAt > RESTART_WINDOW_MS) restarts = 0
        lastRestartAt = now
        if (restarts >= MAX_RESTARTS) {
            _state.value = VmState.Error("VM keeps crashing", "Gave up after $MAX_RESTARTS restarts; export diagnostics")
            return
        }
        restarts++
        val sc = scope ?: return
        sc.launch {
            delay(3000)
            start(context, prefs, sc)
        }
    }

    fun stop() {
        val sup = current ?: return
        _state.value = VmState.Stopping
        _bootStage.value = ""
        Viewer.stop()
        sup.requestStop()
    }

    fun restart(context: Context, prefs: Prefs) {
        val sc = scope ?: return
        stop()
        sc.launch {
            var waited = 0
            while (current != null && waited < 80_000) {
                delay(250)
                waited += 250
            }
            start(context, prefs, sc)
        }
    }

    private fun exitMessage(exit: Supervisor.Exit): String = when (exit.code) {
        0 -> "the guest powered off"
        Supervisor.EXIT_MISSING_BINARIES ->
            "the kernel, stub or supervisor is missing from the APK (build them with scripts/build-kernel.sh)"
        Supervisor.EXIT_SPAWN_FAILED -> "the supervisor could not be started"
        128 + 9 -> "the kernel was killed (SIGKILL); Android may have hit its phantom process limit"
        128 + 11 -> "the kernel crashed with SIGSEGV"
        128 + 6 -> "the kernel aborted (SIGABRT)"
        in 129..160 -> "the kernel died from signal ${exit.code - 128}"
        else -> "the supervisor exited with code ${exit.code}"
    }
}

