/*
 * PDOF - RFB 3.8 client session. Pure Kotlin over any InputStream/OutputStream
 * pair, so the protocol is unit-tested against byte streams on the JVM.
 *
 * Threading: call [handshake] then [runLoop] on one thread; the send* methods
 * may be called from other threads (writes are synchronized).
 */
package io.pdof.app.vnc

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.StandardCharsets

class RfbSession(
    private val input: DataInputStream,
    private val output: OutputStream,
    private val listener: Listener,
    /** Ask only for Raw and CopyRect: the fallback when Tight fails. */
    private val rawOnly: Boolean = false,
) {
    interface Listener {
        fun onServerInfo(name: String, width: Int, height: Int)
        fun onFramebuffer(fb: Framebuffer, x: Int, y: Int, w: Int, h: Int)
        fun onClipboard(text: String)
        fun onBell() {}
    }

    private val fb = Framebuffer()
    private val decoder = RfbDecoder(fb)
    private val writeLock = Any()

    @Volatile private var pixelFormatSent = false
    @Volatile private var lastRequestMs = 0L

    val framebuffer: Framebuffer get() = fb

    /** Completes security, pixel format and encoding negotiation. */
    fun handshake() {
        val version = readVersion()
        val minor = version
        write("RFB 003.008\n".toByteArray(StandardCharsets.US_ASCII))
        val count = input.readUnsignedByte()
        if (count == 0) {
            val reason = readReason()
            throw IOException("server refused connection: $reason")
        }
        val types = IntArray(count) { input.readUnsignedByte() }
        if (!types.contains(Rfb.SEC_NONE)) {
            throw IOException(
                "server offers only security types ${types.joinToString()} ; " +
                    "PDOF needs None (unix socket mode). See DECISIONS.md D4.",
            )
        }
        output.write(Rfb.SEC_NONE); output.flush()
        if (minor >= 8) {
            val result = input.readInt()
            if (result != 0) throw IOException("security handshake failed: $result")
        }
        // Shared session: one viewer, no exclusive lock on the desktop.
        output.write(1); output.flush()

        val width = input.readUnsignedShort()
        val height = input.readUnsignedShort()
        val pf = ByteArray(16)
        input.readFullyOrThrow(pf)
        val nameLen = input.readInt()
        if (nameLen < 0 || nameLen > 1 shl 20) throw IOException("bad desktop name length $nameLen")
        val nameBuf = ByteArray(nameLen)
        input.readFullyOrThrow(nameBuf)
        fb.resize(width, height)
        listener.onServerInfo(String(nameBuf, StandardCharsets.UTF_8), width, height)
        sendPixelFormat()
        sendEncodings()
    }

    private fun readVersion(): Int {
        val buf = ByteArray(12)
        input.readFullyOrThrow(buf)
        val text = String(buf, StandardCharsets.US_ASCII)
        if (!text.startsWith("RFB ")) throw IOException("not an RFB server: ${text.take(12).trim()}")
        val minor = text.substring(8, 11).trim().toIntOrNull()
            ?: throw IOException("bad RFB version: ${text.trim()}")
        return minor
    }

    private fun readReason(): String {
        val len = input.readInt()
        if (len < 0 || len > 1 shl 16) return "(unreadable)"
        val buf = ByteArray(len)
        input.readFullyOrThrow(buf)
        return String(buf, StandardCharsets.UTF_8)
    }

    fun sendPixelFormat() {
        val msg = ByteArray(20)
        msg[0] = 0 // SetPixelFormat
        // 3 padding bytes
        msg[4] = 32 // bits per pixel
        msg[5] = 24 // depth
        msg[6] = 0 // little endian
        msg[7] = 1 // true colour
        putU16(msg, 8, 255) // red max
        putU16(msg, 10, 255)
        putU16(msg, 12, 255)
        msg[14] = 16 // red shift
        msg[15] = 8
        msg[16] = 0
        write(msg)
        pixelFormatSent = true
    }

    fun sendEncodings() {
        val encodings = if (rawOnly) {
            intArrayOf(Rfb.ENC_COPY_RECT, Rfb.ENC_RAW, Rfb.ENC_DESKTOP_SIZE)
        } else {
            intArrayOf(
                Rfb.ENC_TIGHT,
                Rfb.ENC_HEXTILE,
                Rfb.ENC_COPY_RECT,
                Rfb.ENC_RAW,
                Rfb.ENC_DESKTOP_SIZE,
            )
        }
        val msg = ByteArray(4 + encodings.size * 4)
        msg[0] = 2 // SetEncodings
        putU16(msg, 2, encodings.size)
        encodings.forEachIndexed { i, enc ->
            putU32(msg, 4 + i * 4, enc)
        }
        write(msg)
    }

    /**
     * Serves messages until [stop] returns true or the peer closes. Only one
     * framebuffer request is outstanding at a time, so the server paces us.
     */
    fun runLoop(stop: () -> Boolean) {
        requestUpdate(incremental = false)
        while (!stop()) {
            val type = input.readUnsignedByte()
            when (type) {
                Rfb.MSG_FRAMEBUFFER_UPDATE -> handleUpdate()
                Rfb.MSG_SET_COLOUR_MAP -> skipColourMap()
                Rfb.MSG_BELL -> listener.onBell()
                Rfb.MSG_SERVER_CUT_TEXT -> handleCutText()
                else -> throw IOException("unknown server message $type")
            }
            if (stop()) break
            requestUpdate(incremental = true)
        }
    }

    private fun handleUpdate() {
        input.readUnsignedByte() // padding
        val n = input.readUnsignedShort()
        var minX = Int.MAX_VALUE
        var minY = Int.MAX_VALUE
        var maxX = -1
        var maxY = -1
        var needFull = false
        for (i in 0 until n) {
            val x = input.readUnsignedShort()
            val y = input.readUnsignedShort()
            val w = input.readUnsignedShort()
            val h = input.readUnsignedShort()
            val encoding = input.readInt()
            when (encoding) {
                Rfb.ENC_DESKTOP_SIZE -> {
                    fb.resize(w, h)
                    needFull = true
                }
                Rfb.ENC_LAST_RECT -> break
                Rfb.ENC_COPY_RECT -> {
                    val sx = input.readUnsignedShort()
                    val sy = input.readUnsignedShort()
                    fb.copyRect(sx, sy, x, y, w, h)
                    minX = minOf(minX, x); minY = minOf(minY, y)
                    maxX = maxOf(maxX, x + w); maxY = maxOf(maxY, y + h)
                }
                else -> {
                    decoder.readRect(input, x, y, w, h, encoding)
                    minX = minOf(minX, x); minY = minOf(minY, y)
                    maxX = maxOf(maxX, x + w); maxY = maxOf(maxY, y + h)
                }
            }
        }
        if (needFull) {
            listener.onFramebuffer(fb, 0, 0, fb.width, fb.height)
        } else if (maxX > minX && maxY > minY) {
            listener.onFramebuffer(fb, minX, minY, maxX - minX, maxY - minY)
        }
    }

    private fun skipColourMap() {
        input.readUnsignedByte() // padding
        input.readUnsignedShort() // first colour
        val n = input.readUnsignedShort()
        val junk = ByteArray(n * 6)
        input.readFullyOrThrow(junk)
    }

    private fun handleCutText() {
        input.readFullyOrThrow(ByteArray(3))
        val len = input.readInt()
        if (len < 0 || len > 1 shl 20) throw IOException("bad cut text length $len")
        val buf = ByteArray(len)
        input.readFullyOrThrow(buf)
        listener.onClipboard(String(buf, StandardCharsets.ISO_8859_1))
    }

    fun requestUpdate(incremental: Boolean, x: Int = 0, y: Int = 0, w: Int = -1, h: Int = -1) {
        if (!pixelFormatSent) return
        val msg = ByteArray(10)
        msg[0] = 3 // FramebufferUpdateRequest
        msg[1] = if (incremental) 1 else 0
        putU16(msg, 2, x)
        putU16(msg, 4, y)
        putU16(msg, 6, if (w < 0) fb.width else w)
        putU16(msg, 8, if (h < 0) fb.height else h)
        write(msg)
    }

    fun sendPointer(buttonMask: Int, x: Int, y: Int) {
        val msg = ByteArray(6)
        msg[0] = 5 // PointerEvent
        msg[1] = (buttonMask and 0xff).toByte()
        putU16(msg, 2, x.coerceIn(0, 0xffff))
        putU16(msg, 4, y.coerceIn(0, 0xffff))
        write(msg)
    }

    fun sendKey(keysym: Int, down: Boolean) {
        val msg = ByteArray(8)
        msg[0] = 4 // KeyEvent
        msg[1] = if (down) 1 else 0
        putU32(msg, 4, keysym)
        write(msg)
    }

    fun sendCutText(text: String) {
        val bytes = text.toByteArray(StandardCharsets.ISO_8859_1)
        val msg = ByteArray(8 + bytes.size)
        msg[0] = 6 // ClientCutText
        putU32(msg, 4, bytes.size)
        System.arraycopy(bytes, 0, msg, 8, bytes.size)
        write(msg)
    }

    private fun write(bytes: ByteArray) {
        synchronized(writeLock) {
            try {
                output.write(bytes)
                output.flush()
            } catch (e: IOException) {
                // The read loop will see the closed socket; nothing to add here.
            }
        }
    }

    private fun putU16(buf: ByteArray, off: Int, value: Int) {
        buf[off] = ((value shr 8) and 0xff).toByte()
        buf[off + 1] = (value and 0xff).toByte()
    }

    private fun putU32(buf: ByteArray, off: Int, value: Int) {
        buf[off] = ((value shr 24) and 0xff).toByte()
        buf[off + 1] = ((value shr 16) and 0xff).toByte()
        buf[off + 2] = ((value shr 8) and 0xff).toByte()
        buf[off + 3] = (value and 0xff).toByte()
    }

    @Suppress("unused")
    private fun eof(e: EOFException): Nothing = throw IOException("server disconnected: ${e.message}")
}
