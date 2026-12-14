package io.pdof.app.vnc

import android.graphics.Bitmap
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.DataInputStream
import java.io.EOFException
import java.io.File

/** One published framebuffer. [bitmap] is owned by the client; do not mutate. */
data class Frame(val bitmap: Bitmap, val revision: Long)

/**
 * Android side of the viewer: connects the app to the guest's RFB stream on
 * files/vm/vnc.sock and publishes frames to Compose.
 *
 * The socket is created by the supervisor and carries the guest's /dev/ttyS2.
 * wayvnc starts after the compositor does, so this retries for a while.
 */
object Viewer {
    private const val TAG = "PdofViewer"

    private val _frame = MutableStateFlow<Frame?>(null)
    val frame: StateFlow<Frame?> = _frame.asStateFlow()

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _desktopSize = MutableStateFlow(0 to 0)
    val desktopSize: StateFlow<Pair<Int, Int>> = _desktopSize.asStateFlow()

    @Volatile private var session: RfbSession? = null
    @Volatile private var running = false
    private var thread: Thread? = null
    @Volatile private var maxFps = 30
    @Volatile private var rawOnly = false

    private var front: Bitmap? = null
    private var back: Bitmap? = null
    private var revision = 0L
    private var publishedAt = 0L

    fun start(socketPath: String, fps: Int = 30, forceRaw: Boolean = false) {
        stop()
        running = true
        maxFps = fps.coerceIn(5, 60)
        rawOnly = forceRaw
        _error.value = null
        thread = Thread({ runLoop(socketPath) }, "pdof-vnc").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running = false
        try {
            session?.requestUpdate(incremental = false)
        } catch (_: Exception) {
        }
        session = null
        _connected.value = false
        thread?.interrupt()
        thread = null
        closeSocket()
    }

    private var socket: LocalSocket? = null

    private fun closeSocket() {
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
    }

    private fun runLoop(socketPath: String) {
        var attempt = 0
        while (running) {
            val s = try {
                LocalSocket().apply {
                    connect(
                        LocalSocketAddress(socketPath, LocalSocketAddress.Namespace.FILESYSTEM),
                    )
                }
            } catch (e: Exception) {
                attempt++
                if (attempt == 1) Log.i(TAG, "waiting for $socketPath: ${e.message}")
                if (attempt == 200) break // ~60 s at 300 ms
                Thread.sleep(300)
                continue
            }
            socket = s
            attempt = 0
            try {
                s.setReceiveBufferSize(512 * 1024)
            } catch (_: Exception) {
            }
            val decoded = RfbSession(
                DataInputStream(s.inputStream.buffered(256 * 1024)),
                s.outputStream,
                listener,
                rawOnly = rawOnly,
            )
            session = decoded
            try {
                decoded.handshake()
                _connected.value = true
                _error.value = null
                decoded.runLoop { !running }
            } catch (e: RfbUnsupported) {
                Log.w(TAG, "Tight rect unsupported (${e.message}); retrying with Raw only")
                _error.value = "Falling back to Raw encoding: ${e.message}"
                rawOnly = true
                _connected.value = false
                closeSocket()
                session = null
                continue
            } catch (e: EOFException) {
                Log.i(TAG, "guest closed the VNC stream")
            } catch (e: Exception) {
                if (running) {
                    Log.w(TAG, "VNC session ended: ${e.message}")
                    _error.value = e.message
                }
            } finally {
                _connected.value = false
                session = null
                closeSocket()
            }
            if (running) Thread.sleep(500)
        }
    }

    private val listener = object : RfbSession.Listener {
        override fun onServerInfo(name: String, width: Int, height: Int) {
            _desktopSize.value = width to height
            Log.i(TAG, "desktop '$name' ${width}x$height")
        }

        override fun onFramebuffer(fb: Framebuffer, x: Int, y: Int, w: Int, h: Int) {
            if (fb.width <= 0 || fb.height <= 0) return
            val now = System.currentTimeMillis()
            val minInterval = 1000L / maxFps
            val full = (x == 0 && y == 0 && w == fb.width && h == fb.height)
            if (!full && now - publishedAt < minInterval) return

            val bmp = back ?: Bitmap.createBitmap(fb.width, fb.height, Bitmap.Config.ARGB_8888)
                .also { back = it }
            if (bmp.width != fb.width || bmp.height != fb.height) {
                back = Bitmap.createBitmap(fb.width, fb.height, Bitmap.Config.ARGB_8888)
                front = null
            }
            try {
                back!!.setPixels(fb.pixels, y * fb.width + x, fb.width, x, y, w, h)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "bad rect $x,$y ${w}x$h: ${e.message}")
                return
            }
            val done = back!!
            back = front
            front = done
            publishedAt = now
            _frame.value = Frame(done, ++revision)
        }

        override fun onClipboard(text: String) {
            if (text.isBlank()) return
            ClipboardBridge.postFromGuest(text)
        }
    }

    fun pointer(buttonMask: Int, x: Int, y: Int) {
        session?.sendPointer(buttonMask, x, y)
    }

    fun key(keysym: Int, down: Boolean) {
        session?.sendKey(keysym, down)
    }

    fun cutText(text: String) {
        session?.sendCutText(text)
    }
}

/**
 * Clipboard hand-off between the RFB stream and Android. Guest -> host updates
 * arrive from the viewer thread; host -> guest is triggered by the UI.
 */
object ClipboardBridge {
    @Volatile var onGuestText: ((String) -> Unit)? = null

    fun postFromGuest(text: String) {
        onGuestText?.invoke(text)
    }
}

/** Convenience for the viewer: is the guest's VNC socket present yet? */
fun vncSocketPresent(vmDir: File): Boolean = File(vmDir, UmlCommandNames.VNC).exists()

internal object UmlCommandNames {
    const val CONSOLE = "serial.sock"
    const val VNC = "vnc.sock"
    const val SHELL = "shell.sock"
}
