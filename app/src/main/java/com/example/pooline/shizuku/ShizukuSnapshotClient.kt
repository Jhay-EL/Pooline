package com.example.pooline.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SharedMemory
import com.example.pooline.core.ArgbFrame
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Client for 1-shot on-demand screen snapshots via Shizuku UserService.
 * Zero continuous screen capture, zero MediaProjection consent prompt, zero casting icon.
 */
class ShizukuSnapshotClient(private val context: Context) {

    enum class Status {
        READY,
        PERMISSION_REQUIRED,
        NOT_RUNNING
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "PoolineShizukuCap").apply { isDaemon = true }
    }

    @Volatile
    private var service: IShizukuScreenCap? = null
    private var binding = false
    private val pendingBindCallbacks = ArrayList<(IShizukuScreenCap?) -> Unit>()

    private val userServiceArgs: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ShizukuScreenCapService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shizuku_cap")
            .debuggable(false)
            .version(1)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val svc = if (binder != null && binder.pingBinder()) {
                IShizukuScreenCap.Stub.asInterface(binder)
            } else {
                null
            }
            mainHandler.post {
                service = svc
                binding = false
                val callbacks = ArrayList(pendingBindCallbacks)
                pendingBindCallbacks.clear()
                callbacks.forEach { it(svc) }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            mainHandler.post {
                service = null
                binding = false
                val callbacks = ArrayList(pendingBindCallbacks)
                pendingBindCallbacks.clear()
                callbacks.forEach { it(null) }
            }
        }
    }

    fun getStatus(): Status = checkStatus()

    /**
     * Pre-binds the Shizuku UserService in the background so the very first 🎯 tap
     * captures with minimal latency. No capture is performed here.
     */
    fun warmUp() {
        if (checkStatus() == Status.READY) {
            mainHandler.post { ensureBound { } }
        }
    }

    /**
     * Takes exactly ONE clean snapshot using Shizuku and delivers an [ArgbFrame] on the main thread.
     */
    fun captureOnce(maxEdge: Int = 1280, onResult: (ArgbFrame?, String?) -> Unit) {
        when (checkStatus()) {
            Status.NOT_RUNNING -> {
                mainHandler.post { onResult(null, "Shizuku not running") }
                return
            }
            Status.PERMISSION_REQUIRED -> {
                mainHandler.post { onResult(null, "Shizuku permission required") }
                return
            }
            Status.READY -> Unit
        }

        val completed = AtomicBoolean(false)
        val finish: (ArgbFrame?, String?) -> Unit = { frame, err ->
            if (completed.compareAndSet(false, true)) {
                mainHandler.post { onResult(frame, err) }
            }
        }

        val timeoutRunnable = Runnable {
            finish(null, "Shizuku scan timed out")
        }
        mainHandler.postDelayed(timeoutRunnable, CAPTURE_TIMEOUT_MS)

        ensureBound { svc ->
            if (svc == null) {
                mainHandler.removeCallbacks(timeoutRunnable)
                finish(null, "Could not connect to Shizuku service")
                return@ensureBound
            }
            executor.execute {
                val frame = try {
                    val bundle = svc.captureOnce(maxEdge)
                    bundle?.classLoader = SharedMemory::class.java.classLoader
                    val w = bundle?.getInt(ShizukuScreenCapService.KEY_WIDTH, 0) ?: 0
                    val h = bundle?.getInt(ShizukuScreenCapService.KEY_HEIGHT, 0) ?: 0
                    val shm = bundle?.getParcelable(
                        ShizukuScreenCapService.KEY_SHM,
                        SharedMemory::class.java
                    )
                    if (shm != null && w > 0 && h > 0) {
                        try {
                            val buf = shm.mapReadOnly()
                            try {
                                val pixels = IntArray(w * h)
                                buf.asIntBuffer().get(pixels)
                                ArgbFrame(w, h, pixels)
                            } finally {
                                SharedMemory.unmap(buf)
                            }
                        } finally {
                            shm.close()
                        }
                    } else {
                        shm?.close()
                        null
                    }
                } catch (_: Throwable) {
                    service = null
                    null
                }

                mainHandler.removeCallbacks(timeoutRunnable)
                if (frame != null) {
                    finish(frame, null)
                } else {
                    finish(null, "1-shot table scan failed")
                }
            }
        }
    }

    private fun ensureBound(callback: (IShizukuScreenCap?) -> Unit) {
        val current = service
        if (current != null && current.asBinder().pingBinder()) {
            callback(current)
            return
        }
        service = null
        pendingBindCallbacks.add(callback)
        if (!binding) {
            binding = true
            try {
                Shizuku.bindUserService(userServiceArgs, connection)
            } catch (_: Throwable) {
                binding = false
                val cbs = ArrayList(pendingBindCallbacks)
                pendingBindCallbacks.clear()
                cbs.forEach { it(null) }
            }
        }
    }

    fun release() {
        try {
            service?.destroy()
        } catch (_: Throwable) {
        }
        try {
            if (service != null || binding) {
                Shizuku.unbindUserService(userServiceArgs, connection, true)
            }
        } catch (_: Throwable) {
        }
        service = null
        binding = false
        pendingBindCallbacks.clear()
        executor.shutdownNow()
    }

    companion object {
        private const val CAPTURE_TIMEOUT_MS = 2800L

        fun checkStatus(): Status {
            val alive = try {
                Shizuku.pingBinder()
            } catch (_: Throwable) {
                false
            }
            if (!alive) return Status.NOT_RUNNING
            val granted = try {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            } catch (_: Throwable) {
                false
            }
            return if (granted) Status.READY else Status.PERMISSION_REQUIRED
        }

        fun requestPermission(requestCode: Int) {
            try {
                if (Shizuku.pingBinder() && !Shizuku.isPreV11()) {
                    Shizuku.requestPermission(requestCode)
                }
            } catch (_: Throwable) {
            }
        }
    }
}
