package com.example.pooline.core

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure-Kotlin parser for raw Android `/system/bin/screencap` output (no `-p` PNG compression).
 * Supports both 16-byte (Android 10+ with colorspace uint32) and 12-byte legacy headers,
 * and downscales directly into an [ArgbFrame] in a single pass.
 */
object RawScreencapParser {

    const val FORMAT_RGBA_8888 = 1
    const val FORMAT_RGBX_8888 = 2
    const val FORMAT_RGB_888 = 3
    const val FORMAT_RGB_565 = 4
    const val FORMAT_BGRA_8888 = 5

    fun parseAndDownscale(raw: ByteArray, maxEdge: Int = 1280): ArgbFrame? {
        if (raw.size < 16) return null
        val srcW = readU32LE(raw, 0)
        val srcH = readU32LE(raw, 4)
        val format = readU32LE(raw, 8)
        if (srcW !in 32..8192 || srcH !in 32..8192) return null

        val bpp = when (format) {
            FORMAT_RGBA_8888, FORMAT_RGBX_8888, FORMAT_BGRA_8888 -> 4
            FORMAT_RGB_888 -> 3
            FORMAT_RGB_565 -> 2
            else -> return null
        }

        val pixelBytes = srcW.toLong() * srcH.toLong() * bpp.toLong()
        val headerOffset = when {
            raw.size.toLong() == pixelBytes + 16L -> 16
            raw.size.toLong() == pixelBytes + 12L -> 12
            raw.size.toLong() >= pixelBytes + 16L -> {
                val maybeColorspace = readU32LE(raw, 12)
                if (maybeColorspace in 0..16) 16 else 12
            }
            raw.size.toLong() >= pixelBytes + 12L -> 12
            else -> return null
        }

        val clampedMax = maxEdge.coerceIn(128, 2048)
        val largest = max(srcW, srcH)
        val scale = if (largest > clampedMax) clampedMax.toFloat() / largest.toFloat() else 1f
        val outW = (srcW * scale).roundToInt().coerceAtLeast(1)
        val outH = (srcH * scale).roundToInt().coerceAtLeast(1)

        val pixels = IntArray(outW * outH)
        val rowBytes = srcW * bpp
        val boxFilter = srcW.toFloat() / outW.toFloat() >= 1.5f && srcH.toFloat() / outH.toFloat() >= 1.5f

        for (y in 0 until outH) {
            val dstRow = y * outW
            if (!boxFilter) {
                val sy0 = ((y + 0.5f) * srcH / outH).toInt().coerceIn(0, srcH - 1)
                val srcRowOff = headerOffset + sy0 * rowBytes
                for (x in 0 until outW) {
                    val sx0 = ((x + 0.5f) * srcW / outW).toInt().coerceIn(0, srcW - 1)
                    pixels[dstRow + x] = readArgb(raw, srcRowOff + sx0 * bpp, format)
                }
            } else {
                // Center-aligned 2x2 box filter so downscaled ball centers have zero directional shift
                val fyCenter = (y + 0.5f) * srcH / outH - 0.5f
                val sy0 = fyCenter.toInt().coerceIn(0, srcH - 1)
                val sy1 = (sy0 + 1).coerceAtMost(srcH - 1)
                val row0 = headerOffset + sy0 * rowBytes
                val row1 = headerOffset + sy1 * rowBytes
                for (x in 0 until outW) {
                    val fxCenter = (x + 0.5f) * srcW / outW - 0.5f
                    val sx0 = fxCenter.toInt().coerceIn(0, srcW - 1)
                    val sx1 = (sx0 + 1).coerceAtMost(srcW - 1)
                    val p00 = readArgb(raw, row0 + sx0 * bpp, format)
                    val p10 = readArgb(raw, row0 + sx1 * bpp, format)
                    val p01 = readArgb(raw, row1 + sx0 * bpp, format)
                    val p11 = readArgb(raw, row1 + sx1 * bpp, format)
                    val r = (((p00 ushr 16) and 0xFF) + ((p10 ushr 16) and 0xFF) +
                        ((p01 ushr 16) and 0xFF) + ((p11 ushr 16) and 0xFF)) ushr 2
                    val g = (((p00 ushr 8) and 0xFF) + ((p10 ushr 8) and 0xFF) +
                        ((p01 ushr 8) and 0xFF) + ((p11 ushr 8) and 0xFF)) ushr 2
                    val b = ((p00 and 0xFF) + (p10 and 0xFF) + (p01 and 0xFF) + (p11 and 0xFF)) ushr 2
                    pixels[dstRow + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
        }
        return ArgbFrame(outW, outH, pixels)
    }

    private fun readArgb(raw: ByteArray, offset: Int, format: Int): Int {
        return when (format) {
            FORMAT_RGBA_8888, FORMAT_RGBX_8888 -> {
                val r = raw[offset].toInt() and 0xFF
                val g = raw[offset + 1].toInt() and 0xFF
                val b = raw[offset + 2].toInt() and 0xFF
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            FORMAT_BGRA_8888 -> {
                val b = raw[offset].toInt() and 0xFF
                val g = raw[offset + 1].toInt() and 0xFF
                val r = raw[offset + 2].toInt() and 0xFF
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            FORMAT_RGB_888 -> {
                val r = raw[offset].toInt() and 0xFF
                val g = raw[offset + 1].toInt() and 0xFF
                val b = raw[offset + 2].toInt() and 0xFF
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            FORMAT_RGB_565 -> {
                val lo = raw[offset].toInt() and 0xFF
                val hi = raw[offset + 1].toInt() and 0xFF
                val v = lo or (hi shl 8)
                val r = ((v ushr 11) and 0x1F) * 255 / 31
                val g = ((v ushr 5) and 0x3F) * 255 / 63
                val b = (v and 0x1F) * 255 / 31
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            else -> 0xFF000000.toInt()
        }
    }

    private fun readU32LE(b: ByteArray, offset: Int): Int {
        return (b[offset].toInt() and 0xFF) or
            ((b[offset + 1].toInt() and 0xFF) shl 8) or
            ((b[offset + 2].toInt() and 0xFF) shl 16) or
            ((b[offset + 3].toInt() and 0xFF) shl 24)
    }
}
