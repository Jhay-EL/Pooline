package com.example.pooline.shizuku

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.SharedMemory
import android.system.OsConstants
import com.example.pooline.core.ArgbFrame
import com.example.pooline.core.RawScreencapParser
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.system.exitProcess

/**
 * Shizuku UserService running with shell/root privileges.
 * Performs strictly 1-shot on-demand `/system/bin/screencap` ONLY when [captureOnce] is called,
 * with zero continuous screen mirroring or background capture loop.
 */
class ShizukuScreenCapService : IShizukuScreenCap.Stub() {

    override fun captureOnce(maxEdge: Int): Bundle? {
        val targetMax = maxEdge.coerceIn(320, 1920)
        val frame = captureRawFrame(targetMax) ?: capturePngFallbackFrame(targetMax) ?: return null
        return packFrameToBundle(frame)
    }

    override fun destroy() {
        exitProcess(0)
    }

    private fun captureRawFrame(maxEdge: Int): ArgbFrame? {
        return try {
            val proc = ProcessBuilder("/system/bin/screencap")
                .redirectErrorStream(false)
                .start()
            val bytes = proc.inputStream.use { it.readBytes() }
            val exitCode = proc.waitFor()
            if (exitCode != 0 || bytes.size < 16) return null
            RawScreencapParser.parseAndDownscale(bytes, maxEdge)
        } catch (_: Throwable) {
            null
        }
    }

    private fun capturePngFallbackFrame(maxEdge: Int): ArgbFrame? {
        return try {
            val proc = ProcessBuilder("/system/bin/screencap", "-p")
                .redirectErrorStream(false)
                .start()
            val bytes = proc.inputStream.use { it.readBytes() }
            val exitCode = proc.waitFor()
            if (exitCode != 0 || bytes.isEmpty()) return null
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            val w = decoded.width
            val h = decoded.height
            if (w <= 0 || h <= 0) {
                decoded.recycle()
                return null
            }
            val largest = max(w, h)
            val bmp = if (largest > maxEdge) {
                val scale = maxEdge.toFloat() / largest.toFloat()
                val outW = (w * scale).roundToInt().coerceAtLeast(1)
                val outH = (h * scale).roundToInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, outW, outH, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }
            val pixels = IntArray(bmp.width * bmp.height)
            bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            val frame = ArgbFrame(bmp.width, bmp.height, pixels)
            bmp.recycle()
            frame
        } catch (_: Throwable) {
            null
        }
    }

    private fun packFrameToBundle(frame: ArgbFrame): Bundle? {
        val byteCount = frame.pixels.size * 4
        if (byteCount <= 0) return null
        val shm = try {
            SharedMemory.create("pooline_snap", byteCount)
        } catch (_: Throwable) {
            return null
        }
        return try {
            val buffer = shm.mapReadWrite()
            try {
                buffer.asIntBuffer().put(frame.pixels)
            } finally {
                SharedMemory.unmap(buffer)
            }
            shm.setProtect(OsConstants.PROT_READ)
            Bundle().apply {
                putInt(KEY_WIDTH, frame.width)
                putInt(KEY_HEIGHT, frame.height)
                putParcelable(KEY_SHM, shm)
            }
        } catch (_: Throwable) {
            shm.close()
            null
        }
    }

    companion object {
        const val KEY_WIDTH = "w"
        const val KEY_HEIGHT = "h"
        const val KEY_SHM = "shm"
    }
}
