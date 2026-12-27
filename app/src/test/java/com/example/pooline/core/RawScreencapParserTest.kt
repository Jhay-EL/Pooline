package com.example.pooline.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class RawScreencapParserTest {

    @Test
    fun parses16ByteHeaderAndDownscales() {
        val w = 160
        val h = 80
        val raw = ByteArray(16 + w * h * 4)
        writeU32LE(raw, 0, w)
        writeU32LE(raw, 4, h)
        writeU32LE(raw, 8, RawScreencapParser.FORMAT_RGBA_8888)
        writeU32LE(raw, 12, 1) // sRGB colorspace

        // Fill RGBA pixels with (16, 185, 129, 255)
        for (i in 0 until w * h) {
            val o = 16 + i * 4
            raw[o] = 16.toByte()
            raw[o + 1] = 185.toByte()
            raw[o + 2] = 129.toByte()
            raw[o + 3] = 255.toByte()
        }

        val frame = RawScreencapParser.parseAndDownscale(raw, maxEdge = 128)
        assertNotNull(frame)
        assertEquals(128, frame!!.width)
        assertEquals(64, frame.height)
        val p = frame.getPixel(10, 10)
        assertEquals(16, (p ushr 16) and 0xFF)
        assertEquals(185, (p ushr 8) and 0xFF)
        assertEquals(129, p and 0xFF)
    }

    @Test
    fun parsesLegacy12ByteHeader() {
        val w = 128
        val h = 64
        val raw = ByteArray(12 + w * h * 4)
        writeU32LE(raw, 0, w)
        writeU32LE(raw, 4, h)
        writeU32LE(raw, 8, RawScreencapParser.FORMAT_RGBA_8888)

        for (i in 0 until w * h) {
            val o = 12 + i * 4
            raw[o] = 56.toByte()
            raw[o + 1] = 189.toByte()
            raw[o + 2] = 248.toByte()
            raw[o + 3] = 255.toByte()
        }

        val frame = RawScreencapParser.parseAndDownscale(raw, maxEdge = 1280)
        assertNotNull(frame)
        assertEquals(128, frame!!.width)
        assertEquals(64, frame.height)
        val p = frame.getPixel(0, 0)
        assertEquals(56, (p ushr 16) and 0xFF)
        assertEquals(189, (p ushr 8) and 0xFF)
        assertEquals(248, p and 0xFF)
    }

    private fun writeU32LE(b: ByteArray, offset: Int, value: Int) {
        b[offset] = (value and 0xFF).toByte()
        b[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        b[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        b[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }
}
