package vn.maylauncher.car.ui

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vn.maylauncher.car.MayLauncherApp
import vn.maylauncher.car.R
import vn.maylauncher.car.core.LunarCalendarUtil
import vn.maylauncher.car.core.SystemProbe
import vn.maylauncher.car.databinding.ActivityMainBinding
import vn.maylauncher.car.databinding.DialogSettingsBinding
import vn.maylauncher.car.media.MediaBridge
import vn.maylauncher.car.ota.OtaCheckResult
import vn.maylauncher.car.ota.OtaManager
import vn.maylauncher.car.pip.EmbeddedAppHost
import vn.maylauncher.car.telemetry.GpsSpeedTracker
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val appInstance by lazy { application as MayLauncherApp }
    private val prefs by lazy { appInstance.prefs }

    private lateinit var pipHost: EmbeddedAppHost
    private lateinit var mediaBridge: MediaBridge
    private lateinit var gpsTracker: GpsSpeedTracker
    private lateinit var otaManager: OtaManager
    private lateinit var appAdapter: AppDrawerAdapter

    private var isPickingForPip = false
    private val dpiSteps = listOf(160, 200, 240, 280, 320)
    private val clockHandler = Handler(Looper.getMainLooper())
    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dateFormat = SimpleDateFormat("EEEE, dd/MM/yyyy", Locale("vi", "VN"))

    private val clockTick = object : Runnable {
        override fun run() {
            updateClockAndCalendar()
            clockHandler.postDelayed(this, 10_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        otaManager = OtaManager(this)
        setupImmersiveMode()
        setupPipHost()
        setupDock()
        setupMediaWidget()
        setupGpsTracker()
        setupAppDrawer()
        updateClockAndCalendar()
        restoreLastPipApp()
    }

    override fun onResume() {
        super.onResume()
        setupImmersiveMode()
        clockHandler.post(clockTick)
        mediaBridge.start()
        binding.btnGrantMediaAccess.visibility =
            if (mediaBridge.hasNotificationAccess()) View.GONE else View.VISIBLE
        gpsTracker.start()
    }

    override fun onPause() {
        super.onPause()
        clockHandler.removeCallbacks(clockTick)
        mediaBridge.stop()
        gpsTracker.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        pipHost.release()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (binding.appDrawerOverlay.visibility == View.VISIBLE) {
            closeAppDrawer()
            return
        }
        // Launcher root swallows Back press so user stays on Home
        pipHost.sendBackKey()
    }

    private fun setupImmersiveMode() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            )
    }

    private fun setupPipHost() {
        pipHost = EmbeddedAppHost(this, binding.pipSurfaceView) { status ->
            runOnUiThread {
                binding.tvPipModeHint.text = status
                if (binding.pipSurfaceView.visibility == View.VISIBLE) {
                    Toast.makeText(this, status, Toast.LENGTH_SHORT).show()
                }
            }
        }

        val probe = SystemProbe.inspect(this)
        binding.tvDockModeBadge.text = if (probe.isSystemUid) "SYS" else "STD"
        binding.tvDockModeBadge.setTextColor(
            ContextCompat.getColor(this, if (probe.isSystemUid) R.color.accent_green else R.color.accent_cyan)
        )
        binding.tvPipDpi.text = "DPI ${prefs.pipDpi}"

        binding.tvPipDpi.setOnClickListener {
            val nextIdx = (dpiSteps.indexOf(prefs.pipDpi) + 1) % dpiSteps.size
            val nextDpi = dpiSteps[nextIdx]
            prefs.pipDpi = nextDpi
            binding.tvPipDpi.text = "DPI $nextDpi"
            pipHost.updateDpi(nextDpi)
        }

        binding.btnPipBack.setOnClickListener { pipHost.sendBackKey() }
        binding.btnPipFullscreen.setOnClickListener { pipHost.openCurrentFullscreen() }

        binding.btnQuickPipMap.setOnClickListener { openInPip(prefs.mapPackage) }
        binding.btnQuickPipYoutube.setOnClickListener { openInPip("com.google.android.youtube") }
        binding.btnQuickPickPipApp.setOnClickListener { showAppDrawer(pickForPip = true) }
        binding.tvPipAppName.setOnClickListener { showAppDrawer(pickForPip = true) }
    }

    private fun setupDock() {
        binding.btnDockHome.setOnClickListener {
            closeAppDrawer()
        }
        binding.btnDockMap.setOnClickListener {
            closeAppDrawer()
            openInPip(prefs.mapPackage)
        }
        binding.btnDockMusic.setOnClickListener {
            launchPackageNormally(prefs.musicPackage)
        }
        binding.btnDockCar.setOnClickListener {
            val carPkg = prefs.carInfoPackage
            if (carPkg.isNotBlank()) {
                launchPackageNormally(carPkg)
            } else {
                Toast.makeText(
                    this,
                    "Giữ lâu icon app Mazda/Car Info trong Kho Ứng Dụng để gán vào nút Xe",
                    Toast.LENGTH_LONG
                ).show()
                showAppDrawer(pickForPip = false)
            }
        }
        binding.btnDockApps.setOnClickListener {
            if (binding.appDrawerOverlay.visibility == View.VISIBLE) {
                closeAppDrawer()
            } else {
                showAppDrawer(pickForPip = false)
            }
        }
        binding.btnDockSettings.setOnClickListener { showSettingsDialog() }
    }

    private fun setupMediaWidget() {
        mediaBridge = MediaBridge(this) { info ->
            runOnUiThread {
                if (info == null) {
                    binding.tvMediaSource.text = "MEDIA"
                    binding.tvMediaTitle.setText(R.string.no_media_playing)
                    binding.tvMediaArtist.setText(R.string.no_media_subtitle)
                    binding.ivAlbumArt.setImageResource(R.drawable.ic_music)
                    binding.btnMediaPlayPause.setImageResource(R.drawable.ic_play)
                } else {
                    binding.tvMediaSource.text = info.sourcePackage.substringAfterLast('.').uppercase()
                    binding.tvMediaTitle.text = info.title
                    binding.tvMediaArtist.text = info.artist
                    if (info.albumArt != null) {
                        binding.ivAlbumArt.setImageBitmap(info.albumArt)
                    } else {
                        binding.ivAlbumArt.setImageResource(R.drawable.ic_music)
                    }
                    binding.btnMediaPlayPause.setImageResource(
                        if (info.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
                    )
                }
            }
        }

        binding.btnGrantMediaAccess.setOnClickListener { mediaBridge.openNotificationAccessSettings() }
        binding.btnMediaPrev.setOnClickListener { mediaBridge.previous() }
        binding.btnMediaPlayPause.setOnClickListener { mediaBridge.togglePlayPause() }
        binding.btnMediaNext.setOnClickListener { mediaBridge.next() }
    }

    private fun setupGpsTracker() {
        gpsTracker = GpsSpeedTracker(this) { kmh, hasFix ->
            runOnUiThread {
                binding.tvSpeedValue.text = kmh.toString()
                binding.tvGpsStatus.text = if (hasFix) "GPS: Sẵn sàng" else "GPS: Đang tìm"
                binding.tvGpsStatus.setTextColor(
                    ContextCompat.getColor(this, if (hasFix) R.color.accent_green else R.color.accent_amber)
                )
            }
        }
        if (!gpsTracker.hasLocationPermission()) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                REQ_LOCATION
            )
        }
    }

    private fun setupAppDrawer() {
        appAdapter = AppDrawerAdapter(
            onClick = { app ->
                val forPip = isPickingForPip
                closeAppDrawer()
                if (forPip) {
                    openInPip(app.packageName)
                } else {
                    launchPackageNormally(app.packageName)
                }
            },
            onLongClick = { app -> showPinOptionsDialog(app) }
        )
        binding.rvApps.layoutManager = GridLayoutManager(this, 6)
        binding.rvApps.adapter = appAdapter
        binding.btnCloseDrawer.setOnClickListener { closeAppDrawer() }
        loadInstalledApps()
    }

    private fun showAppDrawer(pickForPip: Boolean = false) {
        isPickingForPip = pickForPip
        binding.tvDrawerTitle.text = if (pickForPip) {
            "Chọn App chạy trong khung PiP (1 chạm)"
        } else {
            getString(R.string.all_apps)
        }
        binding.appDrawerOverlay.visibility = View.VISIBLE
        loadInstalledApps()
    }

    private fun closeAppDrawer() {
        isPickingForPip = false
        binding.appDrawerOverlay.visibility = View.GONE
    }

    private fun loadInstalledApps() {
        lifecycleScope.launch {
            val apps = withContext(Dispatchers.IO) {
                val pm = packageManager
                val intent = Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
                pm.queryIntentActivities(intent, 0)
                    .filter { it.activityInfo.packageName != packageName }
                    .map { ri ->
                        InstalledApp(
                            label = ri.loadLabel(pm).toString(),
                            packageName = ri.activityInfo.packageName,
                            icon = ri.loadIcon(pm)
                        )
                    }
                    .sortedBy { it.label.lowercase(Locale.getDefault()) }
            }
            appAdapter.submitList(apps)
        }
    }

    private fun showPinOptionsDialog(app: InstalledApp) {
        val options = arrayOf(
            "Chạy trong khung PiP ngay",
            "Gán vào nút Bản đồ (Dock)",
            "Gán vào nút Nhạc (Dock)",
            "Gán vào nút Xe / Mazda Connect (Dock)",
            "Xem tên gói: ${app.packageName}"
        )
        AlertDialog.Builder(this)
            .setTitle(app.label)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        closeAppDrawer()
                        openInPip(app.packageName)
                    }
                    1 -> {
                        prefs.mapPackage = app.packageName
                        Toast.makeText(this, "Đã gán ${app.label} vào nút Bản đồ", Toast.LENGTH_SHORT).show()
                    }
                    2 -> {
                        prefs.musicPackage = app.packageName
                        Toast.makeText(this, "Đã gán ${app.label} vào nút Nhạc", Toast.LENGTH_SHORT).show()
                    }
                    3 -> {
                        prefs.carInfoPackage = app.packageName
                        Toast.makeText(this, "Đã gán ${app.label} vào nút Xe", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    private fun restoreLastPipApp() {
        val last = prefs.pipPackage
        if (last.isNotBlank() && pipHost.isSystemCapable) {
            openInPip(last)
        }
    }

    private fun openInPip(pkg: String) {
        val appLabel = try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            Toast.makeText(this, "Chưa cài ứng dụng: $pkg", Toast.LENGTH_SHORT).show()
            return
        }

        prefs.pipPackage = pkg
        binding.tvPipAppName.text = appLabel
        if (pipHost.isSystemCapable) {
            binding.pipEmptyState.visibility = View.GONE
            binding.pipSurfaceView.visibility = View.VISIBLE
        }
        pipHost.embedPackage(pkg, prefs.pipDpi)
    }

    private fun launchPackageNormally(pkg: String) {
        val intent = packageManager.getLaunchIntentForPackage(pkg)
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        } else {
            Toast.makeText(this, "Không tìm thấy ứng dụng: $pkg", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateClockAndCalendar() {
        val now = Date()
        val timeText = timeFormat.format(now)
        binding.tvDockTime.text = timeText
        binding.tvBigClock.text = timeText

        val rawDate = dateFormat.format(now)
        binding.tvSolarDate.text = rawDate.replaceFirstChar { it.uppercaseChar() }

        val cal = Calendar.getInstance()
        val lunar = LunarCalendarUtil.solarToLunar(
            cal.get(Calendar.DAY_OF_MONTH),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.YEAR)
        )
        binding.tvLunarDate.text = "Âm lịch: ${lunar.formatShort()}"
    }

    private fun showSettingsDialog() {
        val dlgBinding = DialogSettingsBinding.inflate(layoutInflater)
        val probe = SystemProbe.inspect(this)
        dlgBinding.tvSystemProbeInfo.text = SystemProbe.formatReport(probe)

        val lic = appInstance.licenseManager.getState()
        dlgBinding.tvLicenseInfo.text = buildString {
            appendLine("Gói hiện tại: ${lic.tier}")
            appendLine("Trạng thái: ${lic.note}")
            append("Quyền đã mở: ${lic.unlockedFeatures.joinToString { it.key }}")
        }

        val dialog = AlertDialog.Builder(this)
            .setView(dlgBinding.root)
            .create()

        dlgBinding.btnCheckOta.setOnClickListener {
            dlgBinding.tvOtaStatus.text = "Đang kiểm tra bản cập nhật..."
            lifecycleScope.launch {
                when (val res = otaManager.checkForUpdate(prefs.otaChannel)) {
                    is OtaCheckResult.UpToDate -> {
                        dlgBinding.tvOtaStatus.text = "Bạn đang dùng bản mới nhất (v${res.currentVersion})."
                    }
                    is OtaCheckResult.Error -> {
                        dlgBinding.tvOtaStatus.text = res.message
                    }
                    is OtaCheckResult.UpdateAvailable -> {
                        val rel = res.release
                        dlgBinding.tvOtaStatus.text = "Có bản mới v${rel.versionName}:\n${rel.changelog}\nĐang tải..."
                        val dl = otaManager.downloadAndVerify(rel) { pct ->
                            runOnUiThread { dlgBinding.tvOtaStatus.text = "Đang tải v${rel.versionName}: $pct%" }
                        }
                        dl.onSuccess { apk ->
                            if (gpsTracker.currentSpeedKmh > 0) {
                                dlgBinding.tvOtaStatus.text = "Đã tải xong v${rel.versionName}. Vui lòng dừng xe (0 km/h) để cài đặt an toàn."
                            } else {
                                dlgBinding.tvOtaStatus.text = "Đã xác thực SHA-256. Đang khởi chạy cài đặt..."
                                otaManager.installApk(apk)
                            }
                        }.onFailure { err ->
                            dlgBinding.tvOtaStatus.text = "Lỗi tải OTA: ${err.message}"
                        }
                    }
                }
            }
        }

        dlgBinding.btnOpenAndroidSettings.setOnClickListener {
            dialog.dismiss()
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }

        dlgBinding.btnCloseSettings.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    companion object {
        private const val REQ_LOCATION = 1001
    }
}
