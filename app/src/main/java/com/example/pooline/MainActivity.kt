package com.example.pooline

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import com.example.pooline.databinding.ActivityMainBinding
import com.example.pooline.service.PoolOverlayService
import com.example.pooline.shizuku.ShizukuSnapshotClient
import rikka.shizuku.Shizuku

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        refreshPermissionStatus()
    }

    private val shizukuPermissionListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, _ ->
            if (requestCode == REQ_SHIZUKU_PERMISSION) {
                runOnUiThread { refreshPermissionStatus() }
            }
        }

    private val shizukuBinderReceivedListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread { refreshPermissionStatus() }
    }

    private val shizukuBinderDeadListener = Shizuku.OnBinderDeadListener {
        runOnUiThread { refreshPermissionStatus() }
    }

    private val overlayRunningListener: (Boolean) -> Unit = { running ->
        runOnUiThread { updateOverlayButtonState(running) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        val baseLeft = binding.mainContentContainer.paddingLeft
        val baseTop = binding.mainContentContainer.paddingTop
        val baseRight = binding.mainContentContainer.paddingRight
        val baseBottom = binding.mainContentContainer.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.mainScrollRoot) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            binding.mainContentContainer.updatePadding(
                left = baseLeft + bars.left,
                top = baseTop + bars.top,
                right = baseRight + bars.right,
                bottom = baseBottom + bars.bottom
            )
            insets
        }
        ViewCompat.requestApplyInsets(binding.mainScrollRoot)

        Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        Shizuku.addBinderReceivedListenerSticky(shizukuBinderReceivedListener)
        Shizuku.addBinderDeadListener(shizukuBinderDeadListener)
        PoolOverlayService.addRunningStateListener(overlayRunningListener)
        updateOverlayButtonState(PoolOverlayService.isRunning)

        binding.btnGrantOverlay.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        binding.btnGrantShizuku.setOnClickListener {
            when (ShizukuSnapshotClient.checkStatus()) {
                ShizukuSnapshotClient.Status.PERMISSION_REQUIRED -> {
                    ShizukuSnapshotClient.requestPermission(REQ_SHIZUKU_PERMISSION)
                }
                ShizukuSnapshotClient.Status.NOT_RUNNING -> {
                    val launchShizuku = packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
                    if (launchShizuku != null) {
                        startActivity(launchShizuku)
                    } else {
                        Toast.makeText(
                            this,
                            "Install & start Shizuku to enable 1-shot ball scanning without screen sharing.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                ShizukuSnapshotClient.Status.READY -> refreshPermissionStatus()
            }
        }

        binding.btnGrantNotif.setOnClickListener {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        binding.btnGrantUsage.setOnClickListener {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }

        binding.btnStartOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(
                    this,
                    "Please grant 'Display over apps' first.",
                    Toast.LENGTH_SHORT
                ).show()
                return@setOnClickListener
            }

            val wantScan = binding.switchBallMagnet.isChecked
            if (wantScan && ShizukuSnapshotClient.checkStatus() == ShizukuSnapshotClient.Status.PERMISSION_REQUIRED) {
                ShizukuSnapshotClient.requestPermission(REQ_SHIZUKU_PERMISSION)
                Toast.makeText(
                    this,
                    "Approve Shizuku for 1-shot ball scanning, then tap Launch again.",
                    Toast.LENGTH_SHORT
                ).show()
                return@setOnClickListener
            }

            // No MediaProjection consent dialog — strictly 1-shot Shizuku scan on 🎯 tap!
            val serviceIntent = Intent(this, PoolOverlayService::class.java).apply {
                putExtra(PoolOverlayService.EXTRA_USE_SHIZUKU_SCAN, wantScan)
                putExtra(PoolOverlayService.EXTRA_NO_ANIMATION, !binding.switchAnimations.isChecked)
                putExtra(PoolOverlayService.EXTRA_RESET_CONFIG, binding.switchResetConfig.isChecked)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
            updateOverlayButtonState(true)
            launchTargetGame()
        }

        binding.btnStopOverlay.setOnClickListener {
            stopService(Intent(this, PoolOverlayService::class.java))
            updateOverlayButtonState(false)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionStatus()
        updateOverlayButtonState(PoolOverlayService.isRunning)
    }

    override fun onDestroy() {
        PoolOverlayService.removeRunningStateListener(overlayRunningListener)
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        Shizuku.removeBinderReceivedListener(shizukuBinderReceivedListener)
        Shizuku.removeBinderDeadListener(shizukuBinderDeadListener)
        super.onDestroy()
    }

    private fun updateOverlayButtonState(active: Boolean) {
        binding.btnStopOverlay.visibility = if (active) View.VISIBLE else View.GONE
    }

    private fun refreshPermissionStatus() {
        val overlayGranted = Settings.canDrawOverlays(this)
        binding.overlayPermStatus.text = if (overlayGranted) {
            "Display over apps: Granted ✓"
        } else {
            "Display over apps: Required"
        }
        binding.btnGrantOverlay.visibility = if (overlayGranted) View.GONE else View.VISIBLE

        when (ShizukuSnapshotClient.checkStatus()) {
            ShizukuSnapshotClient.Status.READY -> {
                binding.shizukuPermStatus.text = "Shizuku (1-Shot Ball Scan): Granted ✓"
                binding.btnGrantShizuku.visibility = View.GONE
            }
            ShizukuSnapshotClient.Status.PERMISSION_REQUIRED -> {
                binding.shizukuPermStatus.text = "Shizuku (1-Shot Ball Scan): Authorize"
                binding.btnGrantShizuku.text = "Grant"
                binding.btnGrantShizuku.visibility = View.VISIBLE
            }
            ShizukuSnapshotClient.Status.NOT_RUNNING -> {
                binding.shizukuPermStatus.text = "Shizuku (1-Shot Ball Scan): Not running"
                binding.btnGrantShizuku.text = "Open"
                binding.btnGrantShizuku.visibility = View.VISIBLE
            }
        }

        val notifGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        binding.notifPermStatus.text = if (notifGranted) {
            "Notifications: Granted ✓"
        } else {
            "Notifications: Optional"
        }
        binding.btnGrantNotif.visibility = if (notifGranted) View.GONE else View.VISIBLE

        val appOps = getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
        val usageGranted = appOps?.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            packageName
        ) == AppOpsManager.MODE_ALLOWED
        binding.usagePermStatus.text = if (usageGranted) {
            "Game Auto-Hide (Usage Access): Granted ✓"
        } else {
            "Game Auto-Hide (Usage Access): Recommended"
        }
        binding.btnGrantUsage.visibility = if (usageGranted) View.GONE else View.VISIBLE
    }

    private fun launchTargetGame() {
        val candidates = listOf(TARGET_GAME_PACKAGE, FALLBACK_GAME_PACKAGE)
        for (pkg in candidates) {
            val launchIntent = packageManager.getLaunchIntentForPackage(pkg)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(launchIntent)
                return
            }
        }
        Toast.makeText(
            this,
            "Pocket Lines launched. Switch to your pool game.",
            Toast.LENGTH_LONG
        ).show()
    }

    companion object {
        private const val REQ_SHIZUKU_PERMISSION = 4001
        private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        private const val TARGET_GAME_PACKAGE = "com.minicllip.eightballpool"
        private const val FALLBACK_GAME_PACKAGE = "com.miniclip.eightballpool"
    }
}
