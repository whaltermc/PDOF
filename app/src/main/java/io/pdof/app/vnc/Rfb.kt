/*
 * PDOF - RFB (VNC) decoding, pure Kotlin, no Android imports so it is
 * unit-testable on the JVM.
 *
 * Supported encodings: Raw, CopyRect, Hextile, Tight (copy and palette
 * filters, zlib or uncompressed). Gradient/JPEG Tight rects raise
 * [RfbUnsupported] so the caller can reconnect asking for Raw only.
 */
package io.pdof.app.vnc

import java.io.DataInputStream
import java.io.EOFException
import java.util.zip.DataFormatException
import java.util.zip.Inflater

object Rfb {
    const val ENC_RAW = 0
    const val ENC_COPY_RECT = 1
    const val ENC_HEXTILE = 5
    const val ENC_TIGHT = 7
    const val ENC_DESKTOP_SIZE = -223
    const val ENC_LAST_RECT = -224

    const val MSG_FRAMEBUFFER_UPDATE = 0
    const val MSG_SET_COLOUR_MAP = 1
    const val MSG_BELL = 2
    const val MSG_SERVER_CUT_TEXT = 3

    const val SEC_NONE = 1
}

/** Thrown for a well-formed rect PDOF cannot draw; the connection falls back to Raw. */
class RfbUnsupported(message: String) : Exception(message)

/** Packed ARGB_8888 pixels, origin top-left. */
class Framebuffer {
    var width = 0
        private set
    var height = 0
        private set
    var pixels: IntArray = IntArray(0)
        private set

    fun resize(w: Int, h: Int) {
        if (w == width && h == height) return
        width = w
        height = h
        pixels = IntArray(w * h)
    }
}

class RfbDecoder(private val fb: Framebuffer) {
    private val inflater = Inflater()

    fun resetTight() = inflater.reset()

    /** Reads one rect of w x h at (x, y) in [encoding] from [input]. */
    fun readRect(input: DataInputStream, x: Int, y: Int, w: Int, h: Int, encoding: Int) {
        when (encoding) {
            Rfb.ENC_RAW -> readRaw(input, x, y, w, h)
            Rfb.ENC_HEXTILE -> readHextile(input, x, y, w, h)
            Rfb.ENC_TIGHT -> readTight(input, x, y, w, h)
            else -> throw RfbUnsupported("encoding $encoding")
        }
    }

    private fun readRaw(input: DataInputStream, x: Int, y: Int, w: Int, h: Int) {
        for (row in 0 until h) for (col in 0 until w) put(x + col, y + row, readColour(input))
    }

    /** One pixel in the format PDOF requests: 32 bpp, true colour, BGRX. */
    private fun readColour(input: DataInputStream): Int {
        val b = input.readUnsignedByte()
        val g = input.readUnsignedByte()
        val r = input.readUnsignedByte()
        input.readUnsignedByte()
        return (0xff shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun put(x: Int, y: Int, argb: Int) {
        if (x < 0 || y < 0 || x >= fb.width || y >= fb.height) return
        fb.pixels[y * fb.width + x] = argb
    }

    private fun fill(x: Int, y: Int, w: Int, h: Int, argb: Int) {
        for (row in y until y + h) {
            if (row < 0 || row >= fb.height) continue
            val base = row * fb.width
            for (col in x until x + w) {
                if (col < 0 || col >= fb.width) continue
                fb.pixels[base + col] = argb
            }
        }
    }

    private fun readHextile(input: DataInputStream, x: Int, y: Int, w: Int, h: Int) {
        var ty = 0
        while (ty < h) {
            val th = minOf(16, h - ty)
            var tx = 0
            while (tx < w) {
                val tw = minOf(16, w - tx)
                val mask = input.readUnsignedByte()
                var bg = 0xff000000.toInt()
                var fg = 0xffffffff.toInt()
                if (mask and 0x02 != 0) bg = readColour(input)
                if (mask and 0x04 != 0) fg = readColour(input)
                if (mask and 0x01 != 0) {
                    for (row in 0 until th) for (col in 0 until tw) {
                        put(x + tx + col, y + ty + row, readColour(input))
                    }
                } else {
                    fill(x + tx, y + ty, tw, th, bg)
                    if (mask and 0x08 != 0) {
                        val n = input.readUnsignedByte()
                        repeat(n) {
                            if (mask and 0x10 != 0) fg = readColour(input)
                            val xy = input.readUnsignedByte()
                            val size = input.readUnsignedByte()
                            val sx = (xy shr 4) and 0x0f
                            val sy = xy and 0x0f
                            val sw = ((size shr 4) and 0x0f) + 1
                            val sh = (size and 0x0f) + 1
                            fill(x + tx + sx, y + ty + sy, minOf(sw, tw - sx), minOf(sh, th - sy), fg)
                        }
                    }
                }
                tx += 16
            }
            ty += 16
        }
    }

    private fun readTight(input: DataInputStream, x: Int, y: Int, w: Int, h: Int) {
        val control = input.readUnsignedByte()
        if (control and 0x80 != 0) inflater.reset()
        val filter = control and 0x0f
        if (filter > 1) throw RfbUnsupported("Tight filter $filter (only copy and palette)")
        val len = readCompactLength(input)
        val body = ByteArray(len)
        input.readFully(body)
        when (filter) {
            0 -> {
                val data = inflate(body, w * h * 3)
                for (row in 0 until h) for (col in 0 until w) {
                    val i = (row * w + col) * 3
                    if (i + 2 >= data.size) return
                    val r = data[i].toInt() and 0xff
                    val g = data[i + 1].toInt() and 0xff
                    val b = data[i + 2].toInt() and 0xff
                    put(x + col, y + row, (0xff shl 24) or (r shl 16) or (g shl 8) or b)
                }
            }
            1 -> {
                val size = input.readUnsignedByte() + 1
                val palette = IntArray(size)
                for (i in 0 until size) palette[i] = readColour(input)
                val data = inflate(body, w * h)
                for (row in 0 until h) for (col in 0 until w) {
                    val i = row * w + col
                    if (i >= data.size) return
                    val idx = data[i].toInt() and 0xff
                    if (idx < palette.size) put(x + col, y + row, palette[idx])
                }
            }
        }
    }

    /** Tight compact length: up to three bytes, seven bits each, high bit continues. */
    fun readCompactLength(input: DataInputStream): Int {
        var value = 0
        var shift = 0
        while (shift <= 14) {
            val b = input.readUnsignedByte()
            value = value or ((b and 0x7f) shl shift)
            if (b and 0x80 == 0) return value
            shift += 7
        }
        throw RfbUnsupported("Tight length too long")
    }

    /**
     * Inflates [body] to exactly [need] bytes. A sender may leave a rect
     * uncompressed (compression level 0), so a body without a zlib header is
     * copied as raw bytes.
     */
    private fun inflate(body: ByteArray, need: Int): ByteArray {
        val out = ByteArray(need)
        if (body.isEmpty()) return out
        val looksZlib = body.size >= 2 && (body[0].toInt() and 0x0f) == 8 &&
            (((body[0].toInt() and 0xff) shl 8) or (body[1].toInt() and 0xff)) % 31 == 0
        if (!looksZlib) {
            System.arraycopy(body, 0, out, 0, minOf(body.size, need))
            return out
        }
        inflater.setInput(body)
        var off = 0
        try {
            while (off < need) {
                val n = inflater.inflate(out, off, need - off)
                if (n == 0) {
                    if (inflater.finished() || inflater.needsInput()) break
                } else {
                    off += n
                }
            }
        } catch (e: DataFormatException) {
            throw RfbUnsupported("corrupt Tight data: ${e.message}")
        } finally {
            if (inflater.finished()) inflater.reset()
        }
        return out
    }
}

/** CopyRect source: copies from the framebuffer to itself, overlap-safe. */
fun Framebuffer.copyRect(srcX: Int, srcY: Int, dstX: Int, dstY: Int, w: Int, h: Int) {
    if (srcX == dstX && srcY == dstY) return
    val rows = if (dstY < srcY) 0 until h else (h - 1) downTo 0
    for (r in rows) {
        val sy = srcY + r
        val dy = dstY + r
        if (sy < 0 || sy >= height || dy < 0 || dy >= height) continue
        val srcBase = sy * width
        val dstBase = dy * width
        val cols = if (dstX < srcX) 0 until w else (w - 1) downTo 0
        for (c in cols) {
            val sx = srcX + c
            val dx = dstX + c
            if (sx < 0 || sx >= width || dx < 0 || dx >= width) continue
            pixels[dstBase + dx] = pixels[srcBase + sx]
        }
    }
}

internal fun DataInputStream.readFullyOrThrow(buf: ByteArray) {
    try {
        readFully(buf)
    } catch (e: EOFException) {
        throw EOFException("peer closed the connection")
    }
}
