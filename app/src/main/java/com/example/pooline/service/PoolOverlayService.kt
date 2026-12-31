package com.example.pooline.service

import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.example.pooline.MainActivity
import com.example.pooline.core.ArgbFrame
import com.example.pooline.core.BallMagnetSnapper
import com.example.pooline.core.BallSuitClassifier
import com.example.pooline.core.ButtonPositionPrefs
import com.example.pooline.core.DetectedBall
import com.example.pooline.core.DockButtonPositions
import com.example.pooline.core.PlayerSuit
import com.example.pooline.core.PlayerSuitDetector
import com.example.pooline.core.PointF2
import com.example.pooline.core.PoolAimConfig
import com.example.pooline.core.PoolAimFlags
import com.example.pooline.core.PoolAimGeometry
import com.example.pooline.core.PoolAimSettings
import com.example.pooline.core.PoolAimTheme
import com.example.pooline.core.Rect4
import com.example.pooline.core.SuitDetectionResult
import com.example.pooline.core.SuitSource
import com.example.pooline.overlay.BallHandleView
import com.example.pooline.overlay.BallPickOverlayView
import com.example.pooline.overlay.FloatingMenuButtonView
import com.example.pooline.overlay.PoolAimOverlayView
import com.example.pooline.overlay.PoolAimPanelView
import com.example.pooline.overlay.TableEditOverlayView
import com.example.pooline.shizuku.ShizukuSnapshotClient
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Clean Pocket Lines overlay service with **on-demand 1-shot Shizuku Table Scan**:
 * - Zero continuous screen sharing (`MediaProjection` is never used; no casting icon or consent prompt).
 * - Zero continuous background CV or screen capture.
 * - ONLY when 🎯 is tapped, briefly hides the overlay (~45 ms), takes ONE single Shizuku snapshot,
 *   scans the entire table once to detect all balls, and immediately discards the snapshot after pick.
 */
class PoolOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var displayManager: DisplayManager
    private lateinit var shizukuClient: ShizukuSnapshotClient
    private lateinit var buttonPrefs: ButtonPositionPrefs
    private lateinit var dockPositions: DockButtonPositions
    private var dockBtnSizePx = 88
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scanExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "PoolineTableScan").apply { isDaemon = true }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            handleDisplayMetricsChanged()
        }
    }

    private var screenWidth = 1920
    private var screenHeight = 1080
    private var density = 2f
    private var handleSizePx = 88

    private lateinit var settings: PoolAimSettings
    private var locked = true

    private var overlayView: PoolAimOverlayView? = null
    private var markerHandle: BallHandleView? = null
    private var markerParams: WindowManager.LayoutParams? = null

    private var menuButton: FloatingMenuButtonView? = null
    private var menuParams: WindowManager.LayoutParams? = null
    private var pickButton: FloatingMenuButtonView? = null
    private var pickParams: WindowManager.LayoutParams? = null
    private var hideButton: FloatingMenuButtonView? = null
    private var hideParams: WindowManager.LayoutParams? = null
    private var userHidden = false

    private var panelView: PoolAimPanelView? = null
    private var tableEditView: TableEditOverlayView? = null
    private var ballPickView: BallPickOverlayView? = null

    // Foreground game detector (auto-hides overlay when 8 Ball Pool is not in foreground)
    private var usageStatsManager: UsageStatsManager? = null
    private var overlayVisibleForGame = true
    private var lastKnownForegroundPkg: String? = null
    private val gameWatchdogRunnable = object : Runnable {
        override fun run() {
            checkGameForegroundState()
            mainHandler.postDelayed(this, GAME_POLL_INTERVAL_MS)
        }
    }

    // Strictly 1-shot snapshot state (pixel frame cleared immediately after pick; scanned ball centers kept for redline obstructions)
    private var cleanPickSnapshot: ArgbFrame? = null
    private var detectedTableBalls: List<DetectedBall> = emptyList()
    private var lastScannedBalls: List<DetectedBall> = emptyList()
    private var lastAutoSuitResult: SuitDetectionResult = SuitDetectionResult(PlayerSuit.OPEN, SuitSource.FALLBACK_OPEN, 0f)
    private var lastSuitResult: SuitDetectionResult = SuitDetectionResult(PlayerSuit.OPEN, SuitSource.FALLBACK_OPEN, 0f)
    private var manualSuitOverride: PlayerSuit? = null
    private var pickerShowAllOverride: Boolean = false
    private var lastRackBallCount: Int = 0
    private var scanStale = false
    private var scanInProgress = false
    private val autoSaveRunnable = Runnable { saveConfig(silent = true) }

    private val configFile: File
        get() = File(filesDir, "pool-aim-config.json")

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        displayManager = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        usageStatsManager = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
        shizukuClient = ShizukuSnapshotClient(this)
        buttonPrefs = ButtonPositionPrefs(this)
        displayManager.registerDisplayListener(displayListener, mainHandler)
        density = resources.displayMetrics.density
        handleSizePx = (42f * density).roundToInt().coerceAtLeast(60)
        dockBtnSizePx = (44f * density).roundToInt()
        updateScreenMetrics()
        dockPositions = buttonPrefs.load(
            density = density,
            landscapeWidth = maxOf(screenWidth, screenHeight),
            landscapeHeight = minOf(screenWidth, screenHeight),
            btnSize = dockBtnSizePx
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            setRunningState(false)
            stopSelf()
            return START_NOT_STICKY
        }

        val wantShizukuScan = intent?.getBooleanExtra(EXTRA_USE_SHIZUKU_SCAN, true) ?: true
        val shizukuReady = wantShizukuScan && shizukuClient.getStatus() == ShizukuSnapshotClient.Status.READY

        createNotificationChannel()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(shizukuReady),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        )
        setRunningState(true)

        updateScreenMetrics()
        val defaults = defaultLandscapeSettings()
        val resetConfig = intent?.getBooleanExtra(EXTRA_RESET_CONFIG, false) ?: false
        val loaded = PoolAimConfig.load(configFile, defaults)
        settings = if (resetConfig) {
            loaded.copy(
                tableRect = defaults.tableRect,
                p1 = defaults.p1,
                p2 = defaults.p2,
                marker = defaults.marker
            )
        } else {
            loaded
        }
        val noAnim = intent?.getBooleanExtra(EXTRA_NO_ANIMATION, false) ?: false
        settings = settings.copy(
            flags = settings.flags.copy(
                lines = true,
                snap = wantShizukuScan,
                animate = if (settings.flags.solidLines) false else !noAnim
            )
        )

        setupOverlays()
        checkGameForegroundState()
        startGameWatchdog()

        if (shizukuReady) {
            shizukuClient.warmUp()
            overlayView?.showToast("🎯 Shizuku 1-shot scan ready · Tap 🎯 to detect balls")
        } else if (wantShizukuScan) {
            overlayView?.showToast("Tap 🎯 to center (start & grant Shizuku for auto-scan)")
        } else {
            overlayView?.showToast("Tap 🎯 on any ball to center pocket lines")
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        handleDisplayMetricsChanged()
    }

    private fun handleDisplayMetricsChanged() {
        val prevW = screenWidth
        val prevH = screenHeight
        updateScreenMetrics()
        if (screenWidth != prevW || screenHeight != prevH) {
            val isLandscape = screenWidth > screenHeight
            if (isLandscape && ::settings.isInitialized) {
                val defaults = defaultLandscapeSettings()
                val clampedRect = if (settings.tableRect.width > screenWidth || settings.tableRect.height > screenHeight) {
                    defaults.tableRect
                } else {
                    clampRectToScreen(settings.tableRect)
                }
                settings = settings.copy(
                    tableRect = clampedRect,
                    marker = PoolAimGeometry.clampToRect(settings.marker, clampedRect)
                )
                syncAllViews()
                applyDockButtonPositions(screenWidth, screenHeight)
            }
            checkGameForegroundState()
        }
    }

    private fun applyDockButtonPositions(width: Int, height: Int) {
        if (!::dockPositions.isInitialized) return
        val clamped = dockPositions.clampToBounds(width, height, dockBtnSizePx)
        dockPositions = clamped
        menuParams?.let {
            it.x = clamped.menuX
            it.y = clamped.menuY
            safeUpdateLayout(menuButton, it)
        }
        pickParams?.let {
            it.x = clamped.pickX
            it.y = clamped.pickY
            safeUpdateLayout(pickButton, it)
        }
        hideParams?.let {
            it.x = clamped.hideX
            it.y = clamped.hideY
            safeUpdateLayout(hideButton, it)
        }
    }

    private fun saveButtonPositions() {
        if (::buttonPrefs.isInitialized && ::dockPositions.isInitialized) {
            buttonPrefs.save(dockPositions)
        }
    }

    private fun defaultLandscapeSettings(): PoolAimSettings {
        val landscapeW = maxOf(screenWidth, screenHeight)
        val landscapeH = minOf(screenWidth, screenHeight)
        return PoolAimSettings.defaultForScreen(landscapeW, landscapeH)
    }

    // ---------------- Game Running Auto-Hide Detector ----------------

    private fun startGameWatchdog() {
        mainHandler.removeCallbacks(gameWatchdogRunnable)
        mainHandler.postDelayed(gameWatchdogRunnable, 600L)
    }

    private fun hasUsageStatsPermission(): Boolean {
        val appOps = getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = appOps.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            packageName
        )
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun checkGameForegroundState() {
        // 8 Ball Pool only runs in landscape; portrait means user left the game
        val isLandscape = screenWidth > screenHeight
        if (!isLandscape) {
            setOverlayVisibleForGame(false)
            return
        }

        if (!hasUsageStatsPermission()) {
            // Without Usage Access, fall back to showing in landscape
            setOverlayVisibleForGame(true)
            return
        }

        val usm = usageStatsManager ?: return
        val now = System.currentTimeMillis()
        val events = try {
            usm.queryEvents(now - 60_000L, now)
        } catch (_: Throwable) {
            null
        }
        if (events != null) {
            val ev = UsageEvents.Event()
            var latestPkg: String? = null
            while (events.hasNextEvent()) {
                events.getNextEvent(ev)
                if (ev.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                    latestPkg = ev.packageName
                }
            }
            if (latestPkg != null) {
                lastKnownForegroundPkg = latestPkg
            }
        }

        val fg = lastKnownForegroundPkg
        val inGame = fg == null || fg in GAME_PACKAGES
        setOverlayVisibleForGame(inGame)
    }

    private fun setOverlayVisibleForGame(visible: Boolean) {
        if (overlayVisibleForGame == visible) return
        overlayVisibleForGame = visible
        val dockVis = if (visible) View.VISIBLE else View.GONE
        val linesVis = if (visible && !userHidden) View.VISIBLE else View.GONE
        overlayView?.visibility = linesVis
        markerHandle?.visibility = linesVis
        menuButton?.visibility = dockVis
        pickButton?.visibility = dockVis
        hideButton?.visibility = dockVis
        if (!visible) {
            closePanel()
            closeBallPicker()
            closeTableEditor()
        }
    }

    private fun toggleUserHideOverlay() {
        userHidden = !userHidden
        val linesVis = if (overlayVisibleForGame && !userHidden) View.VISIBLE else View.GONE
        overlayView?.visibility = linesVis
        markerHandle?.visibility = linesVis
        hideButton?.text = if (userHidden) "🙈" else "👁"
        hideButton?.alpha = if (userHidden) 0.65f else 1.0f
        if (userHidden) {
            closePanel()
            closeBallPicker()
            closeTableEditor()
        } else {
            overlayView?.showToast("Overlay shown")
        }
    }

    private fun updateScreenMetrics() {
        val bounds = windowManager.maximumWindowMetrics.bounds
        screenWidth = bounds.width().coerceAtLeast(1)
        screenHeight = bounds.height().coerceAtLeast(1)
    }

    private fun clampRectToScreen(r: Rect4): Rect4 {
        val w = r.width.coerceAtMost(screenWidth.toFloat())
        val h = r.height.coerceAtMost(screenHeight.toFloat())
        val l = r.left.coerceIn(0f, (screenWidth - w).coerceAtLeast(0f))
        val t = r.top.coerceIn(0f, (screenHeight - h).coerceAtLeast(0f))
        return Rect4(l, t, l + w, t + h).normalized()
    }

    // ---------------- Strictly 1-Shot Shizuku Table Scan ----------------

    private fun setOverlayTemporarilyHiddenForScan(hidden: Boolean) {
        if (hidden) {
            overlayView?.visibility = View.INVISIBLE
            markerHandle?.visibility = View.INVISIBLE
            menuButton?.visibility = View.INVISIBLE
            pickButton?.visibility = View.INVISIBLE
            hideButton?.visibility = View.INVISIBLE
            tableEditView?.visibility = View.INVISIBLE
        } else {
            val dockVis = if (overlayVisibleForGame) View.VISIBLE else View.GONE
            val linesVis = if (overlayVisibleForGame && !userHidden) View.VISIBLE else View.GONE
            overlayView?.visibility = linesVis
            markerHandle?.visibility = linesVis
            menuButton?.visibility = dockVis
            pickButton?.visibility = dockVis
            hideButton?.visibility = dockVis
            tableEditView?.visibility = View.VISIBLE
        }
    }

    /**
     * Waits [frames] Choreographer VSync ticks so SurfaceFlinger is guaranteed to composite
     * the hidden overlay state cleanly on both 60 Hz and 120 Hz displays.
     */
    private fun waitFramesThen(frames: Int, action: () -> Unit) {
        if (frames <= 0) {
            action()
            return
        }
        Choreographer.getInstance().postFrameCallback {
            waitFramesThen(frames - 1, action)
        }
    }

    private fun overlayOriginOnScreen(): Pair<Int, Int> {
        val loc = IntArray(2)
        overlayView?.getLocationOnScreen(loc)
        return loc[0] to loc[1]
    }

    private fun tableRectInFrame(frame: ArgbFrame): Rect4? {
        val screenLandscape = screenWidth >= screenHeight
        val frameLandscape = frame.width >= frame.height
        if (screenLandscape != frameLandscape) return null
        val sx = frame.width.toFloat() / screenWidth.toFloat()
        val sy = frame.height.toFloat() / screenHeight.toFloat()
        return Rect4(
            left = (settings.tableRect.left * sx).coerceIn(0f, (frame.width - 1).toFloat()),
            top = (settings.tableRect.top * sy).coerceIn(0f, (frame.height - 1).toFloat()),
            right = (settings.tableRect.right * sx).coerceIn(0f, (frame.width - 1).toFloat()),
            bottom = (settings.tableRect.bottom * sy).coerceIn(0f, (frame.height - 1).toFloat())
        )
    }

    /**
     * Takes ONE clean snapshot via Shizuku ONLY when 🎯 is tapped, scans all balls on the table
     * once (plus detects the active player's suit from the top HUD), and restores the overlay immediately.
     * Zero continuous capture.
     */
    private fun scanTableOnceThen(onComplete: (ArgbFrame?, List<DetectedBall>, SuitDetectionResult, SuitDetectionResult, String?) -> Unit) {
        val defaultSuit = SuitDetectionResult(PlayerSuit.OPEN, SuitSource.FALLBACK_OPEN, 0f)
        if (!settings.flags.snap) {
            onComplete(null, emptyList(), defaultSuit, defaultSuit, null)
            return
        }
        val status = shizukuClient.getStatus()
        if (status != ShizukuSnapshotClient.Status.READY) {
            val msg = when (status) {
                ShizukuSnapshotClient.Status.NOT_RUNNING -> "Shizuku not running — manual tap mode"
                ShizukuSnapshotClient.Status.PERMISSION_REQUIRED -> "Grant Shizuku in Pooline app for auto-scan"
                ShizukuSnapshotClient.Status.READY -> null
            }
            onComplete(null, emptyList(), defaultSuit, defaultSuit, msg)
            return
        }

        if (scanInProgress) return
        scanInProgress = true

        // Hide overlay for 2 VSync frames so SurfaceFlinger composites 1 unobstructed table frame
        setOverlayTemporarilyHiddenForScan(true)
        waitFramesThen(2) {
            shizukuClient.captureOnce(maxEdge = 1280) { frame, err ->
                setOverlayTemporarilyHiddenForScan(false)
                if (frame == null) {
                    scanInProgress = false
                    onComplete(null, emptyList(), defaultSuit, defaultSuit, err ?: "1-shot scan failed — manual tap mode")
                    return@captureOnce
                }
                val tableInFrame = tableRectInFrame(frame)
                val sw = screenWidth
                val sh = screenHeight
                val wantSuitFilter = settings.flags.suitFilter
                val prevAuto = lastAutoSuitResult
                val prevCount = lastRackBallCount
                val curOverride = manualSuitOverride
                if (tableInFrame == null) {
                    scanInProgress = false
                    onComplete(frame, emptyList(), defaultSuit, defaultSuit, null)
                    return@captureOnce
                }
                scanExecutor.execute {
                    val balls = BallMagnetSnapper.scanTableBalls(
                        frame = frame,
                        tableInFrame = tableInFrame,
                        screenWidth = sw,
                        screenHeight = sh
                    )
                    val (autoSuit, resolvedSuit) = if (wantSuitFilter) {
                        val rawHud = PlayerSuitDetector.detectHudSuit(
                            frame = frame,
                            tableInFrame = tableInFrame
                        )
                        val auto = PlayerSuitDetector.resolveRackSuit(
                            hudResult = rawHud,
                            tableBalls = balls,
                            previousResult = prevAuto,
                            previousBallCount = prevCount,
                            manualOverride = null
                        )
                        val resolved = PlayerSuitDetector.resolveRackSuit(
                            hudResult = rawHud,
                            tableBalls = balls,
                            previousResult = prevAuto,
                            previousBallCount = prevCount,
                            manualOverride = curOverride
                        )
                        auto to resolved
                    } else {
                        defaultSuit to defaultSuit
                    }
                    mainHandler.post {
                        scanInProgress = false
                        onComplete(frame, balls, autoSuit, resolvedSuit, null)
                    }
                }
            }
        }
    }

    private fun autoAlignTableViaShizuku() {
        val status = shizukuClient.getStatus()
        if (status != ShizukuSnapshotClient.Status.READY) {
            overlayView?.showToast("Start & grant Shizuku in Pooline to use Auto-Align")
            return
        }
        if (scanInProgress) return
        scanInProgress = true

        setOverlayTemporarilyHiddenForScan(true)
        waitFramesThen(2) {
            shizukuClient.captureOnce(maxEdge = 1280) { frame, err ->
                setOverlayTemporarilyHiddenForScan(false)
                if (frame == null) {
                    scanInProgress = false
                    overlayView?.showToast(err ?: "Auto-Align capture failed")
                    return@captureOnce
                }
                val sw = screenWidth
                val sh = screenHeight
                val hint = settings.tableRect
                scanExecutor.execute {
                    val detected = BallMagnetSnapper.detectTableRect(frame, sw, sh, hint)
                    mainHandler.post {
                        scanInProgress = false
                        if (detected != null) {
                            val clamped = clampRectToScreen(detected)
                            settings = settings.copy(
                                tableRect = clamped,
                                marker = PoolAimGeometry.clampToRect(settings.marker, clamped)
                            )
                            tableEditView?.updateRect(clamped)
                            syncAllViews()
                            overlayView?.showToast("✨ Table auto-aligned to cushions ✔")
                        } else {
                            overlayView?.showToast("Felt bounds unclear — adjust grips manually")
                        }
                    }
                }
            }
        }
    }

    private fun effectiveActiveSuit(): PlayerSuit =
        manualSuitOverride ?: lastAutoSuitResult.suit

    private fun resolveTapPoint(tapPt: PointF2, allowSnap: Boolean): Pair<PointF2, Boolean> {
        if (!allowSnap || !settings.flags.snap) {
            return tapPt to false
        }

        val maxSnapDist = (settings.ballRadius * 2.15f).coerceAtLeast(24f)
        val filterActive = settings.flags.suitFilter && !pickerShowAllOverride
        val suit = effectiveActiveSuit()

        // 1. Prefer an exact playable ball matching the player's suit (prevents touching opponent balls from stealing snap)
        if (filterActive) {
            var nearestTarget: DetectedBall? = null
            var bestTargetDist = maxSnapDist
            for (ball in detectedTableBalls) {
                if (!BallSuitClassifier.isPlayableTarget(ball, suit, filterEnabled = true, showAllOverride = false)) {
                    continue
                }
                val d = hypot((ball.center.x - tapPt.x).toDouble(), (ball.center.y - tapPt.y).toDouble()).toFloat()
                if (d <= bestTargetDist) {
                    bestTargetDist = d
                    nearestTarget = ball
                }
            }
            if (nearestTarget != null) {
                return nearestTarget.center to true
            }
        }

        // 2. Fallback: nearest non-cue scanned ball (tighter radius when suit filter is active so only
        //    a deliberate direct tap locks onto a non-target ball for combos/safeties)
        val fallbackSnapDist = if (filterActive) (settings.ballRadius * 1.05f).coerceAtLeast(14f) else maxSnapDist
        var nearest: DetectedBall? = null
        var bestDist = fallbackSnapDist
        for (ball in detectedTableBalls) {
            if (ball.isCueBall) continue
            val d = hypot((ball.center.x - tapPt.x).toDouble(), (ball.center.y - tapPt.y).toDouble()).toFloat()
            if (d <= bestDist) {
                bestDist = d
                nearest = ball
            }
        }
        if (nearest != null) {
            return nearest.center to true
        }

        // 3. Fallback: local sub-pixel Ball Magnet refinement on the same 1-shot snapshot
        val snapFrame = cleanPickSnapshot ?: return tapPt to false
        val tableInFrame = tableRectInFrame(snapFrame) ?: return tapPt to false
        val (snapped, hit) = BallMagnetSnapper.snapToBallCenter(
            frame = snapFrame,
            tableInFrame = tableInFrame,
            tapInScreen = tapPt,
            screenWidth = screenWidth,
            screenHeight = screenHeight
        )
        // Do not let local magnet silently pull onto a known non-target ball while suit filter is active
        if (hit && filterActive && detectedTableBalls.isNotEmpty()) {
            val pulledOntoNonTarget = detectedTableBalls.any { b ->
                !BallSuitClassifier.isPlayableTarget(b, suit, filterEnabled = true, showAllOverride = false) &&
                    hypot((b.center.x - snapped.x).toDouble(), (b.center.y - snapped.y).toDouble()) < settings.ballRadius * 1.5f
            }
            if (pulledOntoNonTarget) {
                return tapPt to false
            }
        }
        return snapped to hit
    }

    // ---------------- Overlays & Controls ----------------

    private fun setupOverlays() {
        removeAllOverlays()
        overlayVisibleForGame = true

        // 1. Full-screen touch-passthrough Pocket Lines canvas
        val canvas = PoolAimOverlayView(this).apply {
            this.settings = this@PoolOverlayService.settings
            this.scannedBalls = this@PoolOverlayService.lastScannedBalls
            this.activeSuit = this@PoolOverlayService.effectiveActiveSuit()
            this.locked = this@PoolOverlayService.locked
        }
        val canvasParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        windowManager.addView(canvas, canvasParams)
        overlayView = canvas

        // 2. Invisible fine-precision touch handle over marker
        if (settings.flags.lines) {
            addMarkerHandle()
        }

        // 3. Floating ☰ menu button (restores saved position)
        val btnSize = dockBtnSizePx
        val landscapeW = maxOf(screenWidth, screenHeight)
        val landscapeH = minOf(screenWidth, screenHeight)
        dockPositions = buttonPrefs.load(density, landscapeW, landscapeH, btnSize)

        val mParams = WindowManager.LayoutParams(
            btnSize,
            btnSize,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dockPositions.menuX
            y = dockPositions.menuY
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        val mBtn = FloatingMenuButtonView(
            context = this,
            iconText = "☰",
            onDragBy = { dx, dy ->
                mParams.x = (mParams.x + dx).coerceIn(0, (screenWidth - btnSize).coerceAtLeast(0))
                mParams.y = (mParams.y + dy).coerceIn(0, (screenHeight - btnSize).coerceAtLeast(0))
                dockPositions = dockPositions.copy(menuX = mParams.x, menuY = mParams.y)
                safeUpdateLayout(menuButton, mParams)
            },
            onDragEnd = { saveButtonPositions() },
            onToggleMenu = { togglePanel() }
        )
        windowManager.addView(mBtn, mParams)
        menuButton = mBtn
        menuParams = mParams

        // 4. Floating 🎯 1-Shot Scan & Auto-Center Ball button (restores saved position)
        val pkParams = WindowManager.LayoutParams(
            btnSize,
            btnSize,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dockPositions.pickX
            y = dockPositions.pickY
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        val pkBtn = FloatingMenuButtonView(
            context = this,
            iconText = "🎯",
            strokeColor = Color.argb(190, 16, 185, 129),
            onDragBy = { dx, dy ->
                pkParams.x = (pkParams.x + dx).coerceIn(0, (screenWidth - btnSize).coerceAtLeast(0))
                pkParams.y = (pkParams.y + dy).coerceIn(0, (screenHeight - btnSize).coerceAtLeast(0))
                dockPositions = dockPositions.copy(pickX = pkParams.x, pickY = pkParams.y)
                safeUpdateLayout(pickButton, pkParams)
            },
            onDragEnd = { saveButtonPositions() },
            onToggleMenu = { openBallPicker() }
        )
        windowManager.addView(pkBtn, pkParams)
        pickButton = pkBtn
        pickParams = pkParams

        // 5. Floating 👁 / 🙈 1-tap Hide / Unhide Overlay button (restores saved position)
        val hParams = WindowManager.LayoutParams(
            btnSize,
            btnSize,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dockPositions.hideX
            y = dockPositions.hideY
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        val hBtn = FloatingMenuButtonView(
            context = this,
            iconText = if (userHidden) "🙈" else "👁",
            strokeColor = Color.argb(160, 251, 191, 36),
            onDragBy = { dx, dy ->
                hParams.x = (hParams.x + dx).coerceIn(0, (screenWidth - btnSize).coerceAtLeast(0))
                hParams.y = (hParams.y + dy).coerceIn(0, (screenHeight - btnSize).coerceAtLeast(0))
                dockPositions = dockPositions.copy(hideX = hParams.x, hideY = hParams.y)
                safeUpdateLayout(hideButton, hParams)
            },
            onDragEnd = { saveButtonPositions() },
            onToggleMenu = { toggleUserHideOverlay() }
        )
        windowManager.addView(hBtn, hParams)
        hideButton = hBtn
        hideParams = hParams
    }

    private fun addMarkerHandle() {
        removeMarkerHandle()
        val half = handleSizePx / 2
        val params = WindowManager.LayoutParams(
            handleSizePx,
            handleSizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (settings.marker.x - half).roundToInt()
            y = (settings.marker.y - half).roundToInt()
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }

        lateinit var view: BallHandleView
        view = BallHandleView(
            context = this,
            label = "",
            ringColor = settings.colorArgb,
            onDragStart = { overlayView?.activeHandle = true },
            onDragMove = { dx, dy ->
                val raw = PointF2(settings.marker.x + dx * 0.5f, settings.marker.y + dy * 0.5f)
                val clamped = PoolAimGeometry.clampToRect(raw, settings.tableRect)
                settings = settings.copy(marker = clamped)
                // Mark previous scan obstacles stale only if marker is dragged far from any scanned ball
                if (lastScannedBalls.isNotEmpty() && !scanStale) {
                    val nearAnyScanned = lastScannedBalls.any {
                        PoolAimGeometry.dist(it.center, clamped) <= settings.ballRadius * 2.50f
                    }
                    if (!nearAnyScanned) {
                        scanStale = true
                        overlayView?.scanStale = true
                    }
                }
                params.x = (clamped.x - half).roundToInt()
                params.y = (clamped.y - half).roundToInt()
                safeUpdateLayout(view, params)
                overlayView?.settings = settings
            },
            onDragEnd = { overlayView?.activeHandle = false }
        )

        windowManager.addView(view, params)
        markerHandle = view
        markerParams = params
    }

    private fun removeMarkerHandle() {
        safeRemoveView(markerHandle)
        markerHandle = null
        markerParams = null
    }

    private fun openBallPicker() {
        if (ballPickView != null) {
            closeBallPicker()
            return
        }
        if (userHidden) {
            toggleUserHideOverlay()
        }
        closePanel()
        scanTableOnceThen { snapshot, balls, autoSuit, suitResult, note ->
            cleanPickSnapshot = snapshot
            detectedTableBalls = balls
            lastScannedBalls = balls
            // If resolveRackSuit auto-reset override on a new rack, clear stored override too
            if (suitResult.source != SuitSource.MANUAL_OVERRIDE) {
                manualSuitOverride = null
            }
            pickerShowAllOverride = false
            lastAutoSuitResult = autoSuit
            lastSuitResult = suitResult
            if (balls.isNotEmpty()) {
                lastRackBallCount = balls.size
            }
            scanStale = false
            overlayView?.scanStale = false
            overlayView?.scannedBalls = balls
            overlayView?.activeSuit = effectiveActiveSuit()
            if (note != null) {
                overlayView?.showToast(note)
            }
            showBallPickerWindow()
        }
    }

    private fun showBallPickerWindow() {
        if (ballPickView != null) return
        val picker = BallPickOverlayView(
            context = this,
            tableRect = settings.tableRect,
            ballRadius = settings.ballRadius,
            accentColor = settings.colorArgb,
            detectedBalls = detectedTableBalls,
            detectedSuit = lastAutoSuitResult.suit,
            suitSource = lastAutoSuitResult.source,
            initialManualOverride = manualSuitOverride,
            initialShowAllOverride = pickerShowAllOverride,
            suitFilterEnabled = settings.flags.suitFilter,
            allowCombo = settings.flags.combo,
            allowBank = settings.flags.bank,
            allowKick = settings.flags.kick,
            overlayOrigin = { overlayOriginOnScreen() },
            onSuitSelectionChanged = { overrideSuit, showAll ->
                manualSuitOverride = overrideSuit
                pickerShowAllOverride = showAll
                overlayView?.activeSuit = effectiveActiveSuit()
            },
            onPreviewPoint = { pt, allowSnap ->
                val (snapped, _) = resolveTapPoint(pt, allowSnap)
                val clamped = PoolAimGeometry.clampToRect(snapped, settings.tableRect)
                settings = settings.copy(marker = clamped, flags = settings.flags.copy(lines = true))
                syncAllViews()
                clamped
            },
            onConfirmPoint = { pt, allowSnap ->
                val (snapped, magnetHit) = resolveTapPoint(pt, allowSnap)
                val clamped = PoolAimGeometry.clampToRect(snapped, settings.tableRect)
                settings = settings.copy(marker = clamped, flags = settings.flags.copy(lines = true))
                if (markerHandle == null) addMarkerHandle()
                closeBallPicker()
                syncAllViews()
                overlayView?.showToast(
                    if (magnetHit) "🎯 Locked dead-center onto ball ✔" else "Centered pocket lines ✔"
                )
            },
            onCancel = { closeBallPicker() }
        )
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        windowManager.addView(picker, params)
        ballPickView = picker
    }

    private fun closeBallPicker() {
        cleanPickSnapshot = null
        detectedTableBalls = emptyList()
        ballPickView?.let { safeRemoveView(it) }
        ballPickView = null
    }

    private fun togglePanel() {
        if (panelView != null) {
            closePanel()
            return
        }
        val panelWidth = (280f * density).roundToInt()
        val maxPanelHeight = (screenHeight * 0.85f).roundToInt()
        val mParams = menuParams
        val px = if (mParams != null) {
            val rightX = mParams.x + (52f * density).roundToInt()
            if (rightX + panelWidth <= screenWidth) rightX else (mParams.x - panelWidth - (8f * density).roundToInt()).coerceAtLeast(8)
        } else {
            (24f * density).roundToInt()
        }
        val py = (mParams?.y ?: (24f * density).roundToInt()).coerceIn(8, (screenHeight - maxPanelHeight).coerceAtLeast(8))

        val pParams = WindowManager.LayoutParams(
            panelWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = px
            y = py
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }

        val view = PoolAimPanelView(
            context = this,
            initialSettings = settings,
            initialLocked = locked,
            onFlagsChanged = { newFlags -> onFlagsChanged(newFlags) },
            onThicknessChanged = { t ->
                settings = settings.copy(lineThickness = t.coerceIn(1, 10))
                overlayView?.settings = settings
                scheduleAutoSave()
            },
            onLineOpacityChanged = { op ->
                settings = settings.copy(lineOpacity = op.coerceIn(0.15f, 1.0f))
                overlayView?.settings = settings
                scheduleAutoSave()
            },
            onOpacityChanged = { op ->
                settings = settings.copy(overlayOpacity = op.coerceIn(0.3f, 1.0f))
                overlayView?.settings = settings
                scheduleAutoSave()
            },
            onThemeSelected = { theme -> applyTheme(theme) },
            onPickBall = { openBallPicker() },
            onToggleLock = { toggleLock() },
            onReset = { resetLayout() },
            onSave = { saveConfig() },
            onLoad = { loadConfig() },
            onClosePanel = { closePanel() },
            onStopOverlay = { stopSelf() }
        )

        windowManager.addView(view, pParams)
        panelView = view
    }

    private fun closePanel() {
        if (panelView != null) {
            flushAutoSave()
        }
        panelView?.let { safeRemoveView(it) }
        panelView = null
    }

    private fun scheduleAutoSave(delayMs: Long = 250L) {
        mainHandler.removeCallbacks(autoSaveRunnable)
        mainHandler.postDelayed(autoSaveRunnable, delayMs)
    }

    private fun flushAutoSave() {
        mainHandler.removeCallbacks(autoSaveRunnable)
        if (::settings.isInitialized) {
            saveConfig(silent = true)
        }
    }

    private fun onFlagsChanged(newFlags: PoolAimFlags) {
        var adjusted = newFlags
        if (adjusted.snap && shizukuClient.getStatus() != ShizukuSnapshotClient.Status.READY) {
            adjusted = adjusted.copy(snap = false)
            overlayView?.showToast("Start & authorize Shizuku in Pooline for 1-shot ball scan")
            panelView?.syncFromSettings(settings.copy(flags = adjusted), locked)
        }
        val linesChanged = adjusted.lines != settings.flags.lines
        settings = settings.copy(flags = adjusted)
        overlayView?.settings = settings
        scheduleAutoSave()
        if (linesChanged) {
            if (adjusted.lines && markerHandle == null) {
                addMarkerHandle()
            } else if (!adjusted.lines && markerHandle != null) {
                removeMarkerHandle()
            }
        }
    }

    private fun applyTheme(theme: PoolAimTheme) {
        settings = settings.copy(colorArgb = theme.rgbInt)
        markerHandle?.setAccentColor(theme.rgbInt)
        overlayView?.settings = settings
        scheduleAutoSave()
        overlayView?.showToast("Theme: ${theme.name}")
    }

    private fun toggleLock() {
        locked = !locked
        overlayView?.locked = locked
        if (!locked) {
            closePanel()
            openTableEditor()
            overlayView?.showToast("Unlocked 🔓 — drag table or grips")
        } else {
            closeTableEditor()
            panelView?.syncFromSettings(settings, locked)
            overlayView?.showToast("Locked 🔒")
        }
    }

    private fun openTableEditor() {
        if (tableEditView != null) return
        val edit = TableEditOverlayView(
            context = this,
            initialRect = settings.tableRect,
            ballRadiusProvider = { settings.ballRadius },
            overlayOrigin = { overlayOriginOnScreen() },
            onRectChanged = { newRect ->
                val dx = newRect.left - settings.tableRect.left
                val dy = newRect.top - settings.tableRect.top
                val movedOnly = newRect.width == settings.tableRect.width && newRect.height == settings.tableRect.height
                val nextM = if (movedOnly) PointF2(settings.marker.x + dx, settings.marker.y + dy) else settings.marker
                settings = settings.copy(
                    tableRect = newRect,
                    marker = PoolAimGeometry.clampToRect(nextM, newRect)
                )
                syncAllViews()
            },
            onAutoAlign = { autoAlignTableViaShizuku() },
            onLock = {
                locked = true
                overlayView?.locked = true
                closeTableEditor()
                saveConfig(silent = true)
                overlayView?.showToast("Locked 🔒 & saved")
            },
            onReset = {
                resetLayout()
                tableEditView?.updateRect(settings.tableRect)
            }
        )
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        windowManager.addView(edit, params)
        tableEditView = edit
    }

    private fun closeTableEditor() {
        tableEditView?.let { safeRemoveView(it) }
        tableEditView = null
    }

    private fun resetLayout() {
        val defaults = defaultLandscapeSettings()
        settings = settings.copy(
            tableRect = defaults.tableRect,
            marker = defaults.marker
        )
        syncAllViews()
        overlayView?.showToast("Reset table alignment")
    }

    private fun saveConfig(silent: Boolean = false) {
        try {
            PoolAimConfig.save(settings, configFile)
            if (!silent) overlayView?.showToast("Settings saved ✔")
        } catch (_: Throwable) {
            if (!silent) overlayView?.showToast("Could not save settings")
        }
    }

    private fun loadConfig() {
        val defaults = defaultLandscapeSettings()
        settings = PoolAimConfig.load(configFile, defaults)
        if (settings.flags.lines) addMarkerHandle() else removeMarkerHandle()
        syncAllViews()
        panelView?.syncFromSettings(settings, locked)
        overlayView?.showToast("Settings loaded ✔")
    }

    private fun syncAllViews() {
        overlayView?.settings = settings
        overlayView?.scannedBalls = lastScannedBalls
        overlayView?.activeSuit = effectiveActiveSuit()
        overlayView?.scanStale = scanStale
        val half = handleSizePx / 2
        markerParams?.let {
            it.x = (settings.marker.x - half).roundToInt()
            it.y = (settings.marker.y - half).roundToInt()
            safeUpdateLayout(markerHandle, it)
        }
    }

    private fun removeAllOverlays() {
        closeBallPicker()
        closeTableEditor()
        closePanel()
        removeMarkerHandle()
        safeRemoveView(hideButton)
        hideButton = null
        hideParams = null
        safeRemoveView(pickButton)
        pickButton = null
        pickParams = null
        safeRemoveView(menuButton)
        menuButton = null
        menuParams = null
        safeRemoveView(overlayView)
        overlayView = null
    }

    private fun safeRemoveView(view: View?) {
        if (view != null) {
            try {
                windowManager.removeView(view)
            } catch (_: Throwable) {
            }
        }
    }

    private fun safeUpdateLayout(view: View?, params: WindowManager.LayoutParams) {
        if (view != null) {
            try {
                windowManager.updateViewLayout(view, params)
            } catch (_: Throwable) {
            }
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Pooline Pocket Lines",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Active while Pooline displays pocket lines with 1-shot Shizuku table scan."
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(shizukuReady: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, PoolOverlayService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("Pooline Pocket Lines Active")
            .setContentText(
                if (shizukuReady) "🎯 1-shot Shizuku table scan ready · Zero continuous capture"
                else "Tap 🎯 on any ball to center pocket lines"
            )
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopIntent)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        setRunningState(false)
        flushAutoSave()
        saveButtonPositions()
        mainHandler.removeCallbacks(gameWatchdogRunnable)
        scanExecutor.shutdownNow()
        shizukuClient.release()
        try {
            displayManager.unregisterDisplayListener(displayListener)
        } catch (_: Throwable) {
        }
        removeAllOverlays()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.example.pooline.ACTION_STOP"
        const val EXTRA_USE_SHIZUKU_SCAN = "extra_use_shizuku_scan"
        const val EXTRA_NO_ANIMATION = "extra_no_animation"
        const val EXTRA_RESET_CONFIG = "extra_reset_config"

        @Volatile
        var isRunning: Boolean = false
            private set

        private val runningStateListeners = CopyOnWriteArraySet<(Boolean) -> Unit>()

        fun addRunningStateListener(listener: (Boolean) -> Unit) {
            runningStateListeners.add(listener)
        }

        fun removeRunningStateListener(listener: (Boolean) -> Unit) {
            runningStateListeners.remove(listener)
        }

        private fun setRunningState(running: Boolean) {
            if (isRunning == running) return
            isRunning = running
            runningStateListeners.forEach { it(running) }
        }

        private const val CHANNEL_ID = "pooline_pocket_lines"
        private const val NOTIFICATION_ID = 1001
        private const val GAME_POLL_INTERVAL_MS = 1000L
        private val GAME_PACKAGES = setOf(
            "com.miniclip.eightballpool",
            "com.minicllip.eightballpool"
        )
    }
}
