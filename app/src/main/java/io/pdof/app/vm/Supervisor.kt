package io.pdof.app.vm

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.system.Os
import android.system.OsConstants
import android.util.Log
import io.pdof.app.Prefs
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit

/**
 * Owns the UML supervisor process and the guest console.
 *
 * The supervisor creates the sockets and appends the console to
 * <files>/vm/console.log, so this class reads the file for history and
 * serial.sock for live output. That means the boot log survives the app
 * process being killed, which the diagnostics export depends on.
 */
class Supervisor(
    private val context: Context,
    private val prefs: Prefs,
    val launch: UmlLaunch,
) {
    data class Exit(val code: Int, val reachedDesktop: Boolean, val userStop: Boolean)

    @Volatile private var process: Process? = null
    @Volatile private var stopping = false
    @Volatile var reachedDesktop = false
        private set

    private val console = StringBuilder()
    private var reader: Thread? = null
    private var socket: LocalSocket? = null

    val consoleText: String
        @Synchronized get() = console.toString()

    val consoleLog: File get() = File(launch.workDir, UmlCommand.CONSOLE_LOG)

    fun start(onStage: (String) -> Unit, onExit: (Exit) -> Unit) {
        launch.workDir.mkdirs()
        File(launch.workDir, "uml-tmp").mkdirs()
        launch.consoleSocket.delete()
        launch.vncSocket.delete()
        launch.shellSocket.delete()

        loadHistory()
        val pageSize = Os.sysconf(OsConstants._SC_PAGESIZE)
        val missing = requiredBinaries(pageSize).filterNot { it.exists() && it.canExecute() }
        if (missing.isNotEmpty()) {
            onExit(Exit(EXIT_MISSING_BINARIES, false, false))
            appendLine("missing binaries: ${missing.joinToString { it.name }}")
            return
        }

        val pb = ProcessBuilder(launch.argv)
            .directory(launch.workDir)
            .redirectErrorStream(true)
        pb.environment().putAll(launch.env)

        val proc = try {
            pb.start()
        } catch (e: Exception) {
            Log.e(TAG, "cannot start the supervisor", e)
            appendLine("cannot start the supervisor: ${e.message}")
            onExit(Exit(EXIT_SPAWN_FAILED, false, false))
            return
        }
        process = proc

        // stdout/stderr of the supervisor: keep it in the log too.
        Thread({
            try {
                proc.inputStream.bufferedReader().forEachLine { line ->
                    Log.i(TAG, line)
                    appendLine("supervisor: $line")
                }
            } catch (_: Exception) {
            }
        }, "pdof-supervisor-out").apply { isDaemon = true }.start()

        reader = Thread({ readConsole(onStage) }, "pdof-console").apply {
            isDaemon = true
            start()
        }

        Thread({
            val code = try {
                proc.waitFor()
            } catch (e: InterruptedException) {
                -1
            }
            Log.i(TAG, "supervisor exited with $code")
            appendLine("supervisor exited with $code")
            val wasStopping = stopping
            val booted = reachedDesktop
            process = null
            reader?.interrupt()
            closeSocket()
            // Keep the process group from lingering as zombies.
            try {
                proc.destroyForcibly()
            } catch (_: Exception) {
            }
            onExit(Exit(code, booted, wasStopping))
        }, "pdof-supervisor-wait").apply { isDaemon = true }.start()
    }

    /** SIGTERM: the supervisor asks the guest to power off, then forces it. */
    fun requestStop() {
        stopping = true
        val proc = process ?: return
        try {
            proc.destroy()
        } catch (e: Exception) {
            Log.w(TAG, "destroy failed", e)
        }
        Thread({
            if (!proc.waitFor(70, TimeUnit.SECONDS)) {
                Log.w(TAG, "supervisor ignored SIGTERM for 70 s, killing it")
                proc.destroyForcibly()
            }
        }, "pdof-stop").apply { isDaemon = true }.start()
    }

    private fun requiredBinaries(pageSize: Long): List<File> {
        val dir = File(context.applicationInfo.nativeLibraryDir)
        val kernel = UmlCommand.kernelFor(pageSize) ?: return emptyList()
        return listOfNotNull(
            UmlCommand.SUPERVISOR,
            kernel,
            UmlCommand.stubFor(pageSize),
        ).map { File(dir, it) }
    }

    private fun loadHistory() {
        val log = consoleLog
        if (!log.isFile) return
        try {
            RandomAccessFile(log, "r").use { raf ->
                val start = (raf.length() - MAX_CONSOLE_CHARS).coerceAtLeast(0)
                raf.seek(start)
                val bytes = ByteArray((raf.length() - start).toInt())
                raf.readFully(bytes)
                synchronized(this) { console.append(String(bytes, Charsets.UTF_8)) }
            }
        } catch (e: Exception) {
            Log.w(TAG, "cannot read old console.log", e)
        }
    }

    private fun readConsole(onStage: (String) -> Unit) {
        var lastStage = ""
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline && process != null) {
            val s = connect()
            if (s != null) {
                socket = s
                break
            }
            Thread.sleep(150)
        }
        val s = socket
        if (s == null) {
            appendLine("console socket never appeared; reading console.log only")
        }

        val buf = ByteArray(8192)
        try {
            while (process != null || s != null) {
                val so = s?.inputStream ?: break
                val n = so.read(buf)
                if (n < 0) break
                if (n == 0) continue
                val text = String(buf, 0, n, Charsets.UTF_8)
                append(text)
                val stage = stageOf(consoleText)
                if (stage != lastStage) {
                    lastStage = stage
                    onStage(stage)
                }
                if (text.contains(UmlCommand.BOOT_MARKER)) {
                    reachedDesktop = true
                    onStage("desktop ready")
                }
            }
        } catch (e: Exception) {
            if (process != null) Log.d(TAG, "console reading ended: ${e.message}")
        }
    }

    private fun connect(): LocalSocket? = try {
        LocalSocket().apply {
            connect(LocalSocketAddress(launch.consoleSocket.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
        }
    } catch (e: Exception) {
        null
    }

    private fun closeSocket() {
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
    }

    @Synchronized
    private fun append(text: String) {
        console.append(text)
        if (console.length > MAX_CONSOLE_CHARS * 2) {
            console.delete(0, console.length - MAX_CONSOLE_CHARS)
        }
    }

    @Synchronized
    private fun appendLine(line: String) {
        append("$line\n")
    }

    private fun stageOf(text: String): String {
        val tail = text.takeLast(4096)
        return when {
            tail.contains("Kernel panic") || tail.contains("Attempted to kill init") -> "kernel panic"
            tail.contains(UmlCommand.BOOT_MARKER) -> "desktop ready"
            tail.contains("Startup finished") || tail.contains("Reached target") -> "systemd started"
            tail.contains("PDOF_INIT_OK") -> "guest init"
            tail.contains("Linux version") -> "kernel started"
            else -> "starting"
        }
    }

    companion object {
        private const val TAG = "PdofSupervisor"
        private const val MAX_CONSOLE_CHARS = 512 * 1024
        const val EXIT_MISSING_BINARIES = 90
        const val EXIT_SPAWN_FAILED = 91
    }
}

/**
 * Memory accounting for the UML tree. UML runs one host process per guest
 * process, so the honest number is the summed RSS of this app's children
 * (supervisor, kernel, stubs) plus the app itself. Shared guest memory is
 * mapped once per process, so this overstates real use.
 */
object VmMemory {
    fun usedMb(): Long {
        val self = android.os.Process.myPid()
        val children = childrenOf(self)
        var kb = rssKb(self)
        for (pid in children) kb += rssKb(pid)
        return kb / 1024
    }

    fun childPids(): List<Int> = childrenOf(android.os.Process.myPid())

    private fun childrenOf(pid: Int): List<Int> {
        val dir = File("/proc")
        val names = dir.list() ?: return emptyList()
        val out = ArrayList<Int>()
        for (name in names) {
            val child = name.toIntOrNull() ?: continue
            val stat = File(dir, "$name/stat")
            val text = try {
                stat.readText()
            } catch (e: Exception) {
                continue
            }
            // The command name can contain spaces, so parse after the last ')'.
            val idx = text.lastIndexOf(')')
            if (idx < 0 || idx + 2 >= text.length) continue
            val fields = text.substring(idx + 2).split(' ')
            val ppid = fields.getOrNull(1)?.toIntOrNull() ?: continue
            if (ppid == pid) out.add(child)
        }
        return out
    }

    private fun rssKb(pid: Int): Long {
        val status = File("/proc/$pid/status")
        return try {
            status.useLines { lines ->
                lines.firstOrNull { it.startsWith("VmRSS:") }
                    ?.removePrefix("VmRSS:")?.trim()?.substringBefore(' ')?.toLongOrNull() ?: 0L
            }
        } catch (e: Exception) {
            0L
        }
    }
}
