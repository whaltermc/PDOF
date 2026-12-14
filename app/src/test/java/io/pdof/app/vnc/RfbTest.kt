package io.pdof.app.vnc

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInput
import java.io.DataInputStream
import java.nio.charset.StandardCharsets
import java.util.zip.Deflater

/**
 * Protocol tests for the RFB client. A real viewer bug shows up as a black or
 * torn screen on a phone; these run on the JVM instead.
 */
class RfbTest {

    private fun serverHandshake(width: Int, height: Int, name: String = "PDOF"): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("RFB 003.008\n".toByteArray(StandardCharsets.US_ASCII))
        out.write(1) // one security type
        out.write(Rfb.SEC_NONE)
        out.write(byteArrayOf(0, 0, 0, 0)) // SecurityResult ok
        out.write(byteArrayOf(0, 0)) // width placeholder
        val bytes = out.toByteArray()
        bytes[bytes.size - 2] = ((width shr 8) and 0xff).toByte()
        bytes[bytes.size - 1] = (width and 0xff).toByte()
        out.reset()
        out.write(bytes)
        out.write(byteArrayOf(((height shr 8) and 0xff).toByte(), (height and 0xff).toByte()))
        out.write(ByteArray(16)) // server pixel format, ignored by the client
        out.write(byteArrayOf(0, 0, 0, name.length.toByte()))
        out.write(name.toByteArray(StandardCharsets.UTF_8))
        return out.toByteArray()
    }

    private class RecordingListener : RfbSession.Listener {
        var name: String? = null
        var width = 0
        var height = 0
        var frames = 0
        override fun onServerInfo(name: String, width: Int, height: Int) {
            this.name = name
            this.width = width
            this.height = height
        }

        override fun onFramebuffer(fb: Framebuffer, x: Int, y: Int, w: Int, h: Int) {
            frames++
        }

        override fun onClipboard(text: String) {}
    }

    @Test
    fun handshakeReadsServerInit() {
        val input = DataInputStream(ByteArrayInputStream(serverHandshake(4, 2, "pdof-desktop")))
        val output = ByteArrayOutputStream()
        val listener = RecordingListener()
        val session = RfbSession(input, output, listener)
        session.handshake()

        assertEquals("pdof-desktop", listener.name)
        assertEquals(4, listener.width)
        assertEquals(2, listener.height)
        assertEquals(4, session.framebuffer.width)
        // The client answers with its version, then SetPixelFormat and
        // SetEncodings. Offsets: 12-byte version, then 20-byte pixel format.
        val sent = output.toByteArray()
        assertEquals("RFB 003.008\n", String(sent.copyOfRange(0, 12), StandardCharsets.US_ASCII))
        assertEquals(Rfb.SEC_NONE, sent[12].toInt()) // chosen security type
        assertEquals(1, sent[13].toInt()) // ClientInit: shared
        assertEquals(0, sent[14].toInt()) // SetPixelFormat
        assertEquals(2, sent[34].toInt()) // SetEncodings
    }

    @Test
    fun rawRectDecodesBgrxToArgb() {
        val fb = Framebuffer().apply { resize(2, 1) }
        val decoder = RfbDecoder(fb)
        // Pixel 1 = red (BGRX 0,0,255), pixel 2 = blue (255,0,0).
        val rect = byteArrayOf(
            0, 0, 255.toByte(), 0,
            255.toByte(), 0, 0, 0,
        )
        decoder.readRect(DataInputStream(ByteArrayInputStream(rect)), 0, 0, 2, 1, Rfb.ENC_RAW)
        assertEquals(0xffff0000.toInt(), fb.pixels[0])
        assertEquals(0xff0000ff.toInt(), fb.pixels[1])
    }

    @Test
    fun tightCopyFilterInflatesAndDecodes() {
        val fb = Framebuffer().apply { resize(3, 1) }
        val decoder = RfbDecoder(fb)
        // Tight's copy filter sends RGB triples, not the pixel format bytes.
        val raw = byteArrayOf(
            255.toByte(), 0, 0,
            0, 255.toByte(), 0,
            0, 0, 255.toByte(),
        )
        val deflater = Deflater(9)
        deflater.setInput(raw)
        deflater.finish()
        val compressed = ByteArray(64)
        val n = deflater.deflate(compressed)
        deflater.end()

        val msg = ByteArrayOutputStream()
        msg.write(0x00) // no reset, filter 0 (copy), default zlib level
        msg.write(n) // compact length, single byte for n < 128
        msg.write(compressed, 0, n)

        decoder.readRect(
            DataInputStream(ByteArrayInputStream(msg.toByteArray())),
            0, 0, 3, 1, Rfb.ENC_TIGHT,
        )
        assertEquals(0xffff0000.toInt(), fb.pixels[0])
        assertEquals(0xff00ff00.toInt(), fb.pixels[1])
        assertEquals(0xff0000ff.toInt(), fb.pixels[2])
    }

    @Test
    fun tightCompactLengthUsesContinuationBit() {
        val decoder = RfbDecoder(Framebuffer().apply { resize(1, 1) })
        // 127 | 1<<7 = 255 -> bytes ff 01 means 127 + (1 << 7) = 255.
        val stream = DataInputStream(ByteArrayInputStream(byteArrayOf(0xff.toByte(), 0x01)))
        assertEquals(255, decoder.readCompactLength(stream))
    }

    @Test
    fun hextileBackgroundAndSubrect() {
        val fb = Framebuffer().apply { resize(16, 16) }
        val decoder = RfbDecoder(fb)
        val out = ByteArrayOutputStream()
        out.write(0x0e) // background + foreground specified + any subrects
        out.write(byteArrayOf(0, 0, 0, 0)) // background black (BGRX)
        out.write(byteArrayOf(0, 0, 255.toByte(), 0)) // foreground red (BGRX)
        out.write(1) // one subrect
        out.write(0x00) // at 0,0
        out.write(0x00) // 1x1
        decoder.readRect(DataInputStream(ByteArrayInputStream(out.toByteArray())), 0, 0, 16, 16, Rfb.ENC_HEXTILE)
        assertEquals(0xffff0000.toInt(), fb.pixels[0])
        assertEquals(0xff000000.toInt(), fb.pixels[1])
        assertEquals(0xff000000.toInt(), fb.pixels[16])
    }

    @Test
    fun copyRectMovesPixelsInPlace() {
        val fb = Framebuffer().apply { resize(2, 2) }
        fb.pixels[0] = 0xff112233.toInt()
        fb.pixels[1] = 0xff445566.toInt()
        fb.copyRect(0, 0, 0, 1, 2, 1)
        assertEquals(0xff112233.toInt(), fb.pixels[2])
        assertEquals(0xff445566.toInt(), fb.pixels[3])
    }

    @Test
    fun desktopSizePseudoEncodingResizes() {
        val fb = Framebuffer().apply { resize(2, 2) }
        val decoder = RfbDecoder(fb)
        // RfbSession owns resizing, so this only proves the encoder id is not
        // mistaken for a pixel encoding by the decoder.
        try {
            decoder.readRect(DataInputStream(ByteArrayInputStream(ByteArray(4))), 0, 0, 1, 1, Rfb.ENC_DESKTOP_SIZE)
            throw AssertionError("desktop size must not decode as pixels")
        } catch (e: RfbUnsupported) {
            assertTrue(e.message!!.contains("encoding"))
        }
    }
}
