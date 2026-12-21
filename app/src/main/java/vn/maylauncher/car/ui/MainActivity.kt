package vn.maylauncher.car.ui

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import android.widget.SeekBar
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
import vn.maylauncher.car.core.PipLayoutMode
import vn.maylauncher.car.core.SystemProbe
import vn.maylauncher.car.databinding.ActivityMainBinding
import vn.maylauncher.car.databinding.DialogPipSettingsBinding
import vn.maylauncher.car.databinding.DialogSettingsBinding
import vn.maylauncher.car.databinding.ViewPipSlotBinding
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

    private val pipSlotBindings = mutableMapOf<Int, ViewPipSlotBinding>()
    private val pipHosts = mutableMapOf<Int, EmbeddedAppHost>()
    private var lastFocusedPipSlot = 1

    private lateinit var mediaBridge: MediaBridge
    private lateinit var gpsTracker: GpsSpeedTracker
    private lateinit var otaManager: OtaManager
    private lateinit var appAdapter: AppDrawerAdapter

    /** null = normal app launch; 1/2/3 = pick app directly for that PiP slot. */
    private var pickingPipSlot: Int? = null
    private var onPickedFromSettingsCallback: ((String) -> Unit)? = null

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
        setupMultiPipSlots()
        setupDock()
        setupMediaWidget()
        setupGpsTracker()
        setupAppDrawer()
        updateClockAndCalendar()
        applyPipLayout(restoreApps = prefs.autoRestorePip)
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
        pipHosts.values.forEach { it.release() }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (binding.appDrawerOverlay.visibility == View.VISIBLE) {
            closeAppDrawer()
            return
        }
        pipHosts[lastFocusedPipSlot]?.sendBackKey()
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

    private fun setupMultiPipSlots() {
        pipSlotBindings[1] = binding.pipSlot1
        pipSlotBindings[2] = binding.pipSlot2
        pipSlotBindings[3] = binding.pipSlot3

        val probe = SystemProbe.inspect(this)
        binding.tvDockModeBadge.text = if (probe.isSystemUid) "SYS" else "STD"
        binding.tvDockModeBadge.setTextColor(
            ContextCompat.getColor(this, if (probe.isSystemUid) R.color.accent_green else R.color.accent_cyan)
        )

        val badgeColors = mapOf(
            1 to R.color.accent_cyan,
            2 to R.color.accent_green,
            3 to R.color.accent_amber
        )

        for (slot in 1..3) {
            val slotBinding = pipSlotBindings[slot] ?: continue
            slotBinding.tvPipSlotBadge.text = "PiP $slot"
            slotBinding.tvPipSlotBadge.setTextColor(
                ContextCompat.getColor(this, badgeColors[slot] ?: R.color.accent_cyan)
            )
            slotBinding.tvPipEmptyTitle.text = "Khung PiP $slot"
            slotBinding.tvPipDpi.text = prefs.getPipDpi(slot).toString()

            val host = EmbeddedAppHost(this, slot, slotBinding.pipTextureView) { status ->
                runOnUiThread {
                    slotBinding.tvPipModeHint.text = status
                }
            }
            pipHosts[slot] = host

            slotBinding.tvPipAppName.setOnClickListener {
                lastFocusedPipSlot = slot
                showAppDrawer(pickSlot = slot)
            }
            slotBinding.btnQuickPickPipApp.setOnClickListener {
                lastFocusedPipSlot = slot
                showAppDrawer(pickSlot = slot)
            }
            slotBinding.tvPipDpi.setOnClickListener {
                lastFocusedPipSlot = slot
                val current = prefs.getPipDpi(slot)
                val nextDpi = dpiSteps[(dpiSteps.indexOf(current) + 1) % dpiSteps.size]
                prefs.setPipDpi(slot, nextDpi)
                slotBinding.tvPipDpi.text = nextDpi.toString()
                host.updateDpi(nextDpi)
            }
            slotBinding.btnPipBack.setOnClickListener {
                lastFocusedPipSlot = slot
                host.sendBackKey()
            }
            slotBinding.btnPipFullscreen.setOnClickListener {
                lastFocusedPipSlot = slot
                host.openCurrentFullscreen()
            }
        }
    }

    /**
     * Dynamically rearranges PiP 1, PiP 2, PiP 3, and the Right Widget Column
     * according to the user's selected PipLayoutMode and split ratio.
     */
    private fun applyPipLayout(restoreApps: Boolean) {
        val mode = prefs.pipLayoutMode
        val mainRatio = prefs.pipMainRatio.toFloat()
        val secondaryRatio = (100f - mainRatio).coerceAtLeast(30f)
        val gapPx = dpToPx(12)

        val slot1Root = binding.pipSlot1.root
        val slot2Root = binding.pipSlot2.root
        val slot3Root = binding.pipSlot3.root
        val secGroup = binding.secondaryPipGroup
        val rightCol = binding.rightColumn

        when (mode) {
            PipLayoutMode.ONE_PIP_WIDGET -> {
                slot1Root.visibility = View.VISIBLE
                setHorizontalWeight(slot1Root, 62f, 0)

                secGroup.visibility = View.GONE
                slot2Root.visibility = View.GONE
                slot3Root.visibility = View.GONE

                rightCol.visibility = View.VISIBLE
                setHorizontalWeight(rightCol, 38f, gapPx)
            }

            PipLayoutMode.TWO_PIP_FULL -> {
                slot1Root.visibility = View.VISIBLE
                setHorizontalWeight(slot1Root, mainRatio, 0)

                secGroup.visibility = View.VISIBLE
                secGroup.orientation = LinearLayout.VERTICAL
                setHorizontalWeight(secGroup, secondaryRatio, gapPx)

                slot2Root.visibility = View.VISIBLE
                setVerticalWeight(slot2Root, 1f, 0)
                slot3Root.visibility = View.GONE

                rightCol.visibility = View.GONE
            }

            PipLayoutMode.TWO_PIP_WIDGET -> {
                slot1Root.visibility = View.VISIBLE
                setHorizontalWeight(slot1Root, 36f, 0)

                secGroup.visibility = View.VISIBLE
                secGroup.orientation = LinearLayout.VERTICAL
                setHorizontalWeight(secGroup, 35f, gapPx)

                slot2Root.visibility = View.VISIBLE
                setVerticalWeight(slot2Root, 1f, 0)
                slot3Root.visibility = View.GONE

                rightCol.visibility = View.VISIBLE
                setHorizontalWeight(rightCol, 29f, gapPx)
            }

            PipLayoutMode.THREE_PIP_STACKED -> {
                slot1Root.visibility = View.VISIBLE
                setHorizontalWeight(slot1Root, mainRatio, 0)

                secGroup.visibility = View.VISIBLE
                secGroup.orientation = LinearLayout.VERTICAL
                setHorizontalWeight(secGroup, secondaryRatio, gapPx)

                slot2Root.visibility = View.VISIBLE
                setVerticalWeight(slot2Root, 1f, 0)
                slot3Root.visibility = View.VISIBLE
                setVerticalWeight(slot3Root, 1f, gapPx)

                rightCol.visibility = View.GONE
            }

            PipLayoutMode.THREE_PIP_COLUMNS -> {
                slot1Root.visibility = View.VISIBLE
                setHorizontalWeight(slot1Root, 33.4f, 0)

                secGroup.visibility = View.VISIBLE
                secGroup.orientation = LinearLayout.HORIZONTAL
                setHorizontalWeight(secGroup, 66.6f, gapPx)

                slot2Root.visibility = View.VISIBLE
                setHorizontalWeight(slot2Root, 1f, 0)
                slot3Root.visibility = View.VISIBLE
                setHorizontalWeight(slot3Root, 1f, gapPx)

                rightCol.visibility = View.GONE
            }
        }

        // Release VirtualDisplays for hidden slots to preserve RAM/CPU on SDM450
        for (slot in 1..3) {
            if (slot > mode.visiblePipCount) {
                pipHosts[slot]?.release()
            } else {
                val slotBinding = pipSlotBindings[slot]
                slotBinding?.tvPipDpi?.text = prefs.getPipDpi(slot).toString()
                val pkg = prefs.getPipPackage(slot)
                if (pkg.isBlank()) {
                    slotBinding?.tvPipAppName?.text = "Chạm để chọn ứng dụng"
                    slotBinding?.pipEmptyState?.visibility = View.VISIBLE
                    slotBinding?.pipTextureView?.visibility = View.GONE
                } else if (restoreApps && pipHosts[slot]?.isSystemCapable == true) {
                    // Stagger startup slightly (220ms, 560ms, 900ms) for smooth multi-PiP launch
                    openInPip(slot, pkg, delayMs = 220L + (slot - 1) * 340L)
                } else {
                    slotBinding?.tvPipAppName?.text = getAppLabelOrPackage(pkg)
                }
            }
        }
    }

    private fun setHorizontalWeight(view: View, weight: Float, marginStartPx: Int) {
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight)
        lp.marginStart = marginStartPx
        lp.topMargin = 0
        view.layoutParams = lp
    }

    private fun setVerticalWeight(view: View, weight: Float, marginTopPx: Int) {
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, weight)
        lp.marginStart = 0
        lp.topMargin = marginTopPx
        view.layoutParams = lp
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    private fun setupDock() {
        binding.btnDockHome.setOnClickListener {
            closeAppDrawer()
        }
        binding.btnDockMap.setOnClickListener {
            closeAppDrawer()
            openInPip(1, prefs.mapPackage)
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
                showAppDrawer(pickSlot = null)
            }
        }
        binding.btnDockApps.setOnClickListener {
            if (binding.appDrawerOverlay.visibility == View.VISIBLE) {
                closeAppDrawer()
            } else {
                showAppDrawer(pickSlot = null)
            }
        }
        binding.btnDockPipConfig.setOnClickListener {
            closeAppDrawer()
            showPipSettingsDialog()
        }
        binding.btnDockSettings.setOnClickListener {
            closeAppDrawer()
            showSettingsDialog()
        }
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
                val targetSlot = pickingPipSlot
                val callback = onPickedFromSettingsCallback
                closeAppDrawer()
                when {
                    callback != null -> callback(app.packageName)
                    targetSlot != null -> openInPip(targetSlot, app.packageName)
                    else -> launchPackageNormally(app.packageName)
                }
            },
            onLongClick = { app -> showPinOptionsDialog(app) }
        )
        binding.rvApps.layoutManager = GridLayoutManager(this, 6)
        binding.rvApps.adapter = appAdapter
        binding.btnCloseDrawer.setOnClickListener { closeAppDrawer() }
        loadInstalledApps()
    }

    private fun showAppDrawer(pickSlot: Int?, onPicked: ((String) -> Unit)? = null) {
        pickingPipSlot = pickSlot
        onPickedFromSettingsCallback = onPicked
        binding.tvDrawerTitle.text = if (pickSlot != null) {
            "Chọn App cho Khung PiP $pickSlot (Chạm 1 lần)"
        } else {
            getString(R.string.all_apps)
        }
        binding.appDrawerOverlay.visibility = View.VISIBLE
        loadInstalledApps()
    }

    private fun closeAppDrawer() {
        pickingPipSlot = null
        onPickedFromSettingsCallback = null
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
            "Mở trong Khung PiP 1",
            "Mở trong Khung PiP 2",
            "Mở trong Khung PiP 3",
            "Gán vào nút Bản đồ (Dock)",
            "Gán vào nút Nhạc (Dock)",
            "Gán vào nút Xe / Mazda Connect (Dock)"
        )
        AlertDialog.Builder(this)
            .setTitle(app.label)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        closeAppDrawer()
                        openInPip(1, app.packageName)
                    }
                    1 -> {
                        closeAppDrawer()
                        if (prefs.pipLayoutMode.visiblePipCount < 2) {
                            prefs.pipLayoutMode = PipLayoutMode.TWO_PIP_FULL
                            applyPipLayout(restoreApps = false)
                        }
                        openInPip(2, app.packageName)
                    }
                    2 -> {
                        closeAppDrawer()
                        if (prefs.pipLayoutMode.visiblePipCount < 3) {
                            prefs.pipLayoutMode = PipLayoutMode.THREE_PIP_STACKED
                            applyPipLayout(restoreApps = false)
                        }
                        openInPip(3, app.packageName)
                    }
                    3 -> {
                        prefs.mapPackage = app.packageName
                        Toast.makeText(this, "Đã gán ${app.label} vào nút Bản đồ", Toast.LENGTH_SHORT).show()
                    }
                    4 -> {
                        prefs.musicPackage = app.packageName
                        Toast.makeText(this, "Đã gán ${app.label} vào nút Nhạc", Toast.LENGTH_SHORT).show()
                    }
                    5 -> {
                        prefs.carInfoPackage = app.packageName
                        Toast.makeText(this, "Đã gán ${app.label} vào nút Xe", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    /**
     * Dedicated Multi-PiP Settings Dialog (1~3 PiP layout, ratio, app assignment & DPI per slot).
     */
    private fun showPipSettingsDialog() {
        val dlgBinding = DialogPipSettingsBinding.inflate(layoutInflater)

        when (prefs.pipLayoutMode) {
            PipLayoutMode.ONE_PIP_WIDGET -> dlgBinding.rbMode1PipWidget.isChecked = true
            PipLayoutMode.TWO_PIP_FULL -> dlgBinding.rbMode2PipFull.isChecked = true
            PipLayoutMode.TWO_PIP_WIDGET -> dlgBinding.rbMode2PipWidget.isChecked = true
            PipLayoutMode.THREE_PIP_STACKED -> dlgBinding.rbMode3PipStacked.isChecked = true
            PipLayoutMode.THREE_PIP_COLUMNS -> dlgBinding.rbMode3PipColumns.isChecked = true
        }

        val currentRatio = prefs.pipMainRatio
        dlgBinding.seekSplitRatio.progress = (currentRatio - 40).coerceIn(0, 30)
        dlgBinding.tvSplitRatioValue.text = "${currentRatio}% / ${100 - currentRatio}%"
        dlgBinding.seekSplitRatio.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val r = 40 + progress
                dlgBinding.tvSplitRatioValue.text = "${r}% / ${100 - r}%"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        dlgBinding.swAutoRestorePip.isChecked = prefs.autoRestorePip

        val tempPkgs = mutableMapOf(
            1 to prefs.getPipPackage(1),
            2 to prefs.getPipPackage(2),
            3 to prefs.getPipPackage(3)
        )
        val tempDpis = mutableMapOf(
            1 to prefs.getPipDpi(1),
            2 to prefs.getPipDpi(2),
            3 to prefs.getPipDpi(3)
        )

        fun refreshSlotLabels() {
            dlgBinding.tvSlot1App.text = tempPkgs[1].takeIf { !it.isNullOrBlank() }?.let { getAppLabelOrPackage(it) } ?: "Chưa chọn"
            dlgBinding.tvSlot2App.text = tempPkgs[2].takeIf { !it.isNullOrBlank() }?.let { getAppLabelOrPackage(it) } ?: "Chưa chọn"
            dlgBinding.tvSlot3App.text = tempPkgs[3].takeIf { !it.isNullOrBlank() }?.let { getAppLabelOrPackage(it) } ?: "Chưa chọn"
            dlgBinding.btnSlot1Dpi.text = "DPI ${tempDpis[1]}"
            dlgBinding.btnSlot2Dpi.text = "DPI ${tempDpis[2]}"
            dlgBinding.btnSlot3Dpi.text = "DPI ${tempDpis[3]}"
        }
        refreshSlotLabels()

        val dialog = AlertDialog.Builder(this)
            .setView(dlgBinding.root)
            .create()

        fun pickAppForSlot(slot: Int) {
            dialog.hide()
            showAppDrawer(pickSlot = slot) { pickedPkg ->
                tempPkgs[slot] = pickedPkg
                refreshSlotLabels()
                dialog.show()
            }
        }

        fun cycleDpi(slot: Int) {
            val cur = tempDpis[slot] ?: 240
            tempDpis[slot] = dpiSteps[(dpiSteps.indexOf(cur) + 1) % dpiSteps.size]
            refreshSlotLabels()
        }

        dlgBinding.btnPickSlot1.setOnClickListener { pickAppForSlot(1) }
        dlgBinding.btnPickSlot2.setOnClickListener { pickAppForSlot(2) }
        dlgBinding.btnPickSlot3.setOnClickListener { pickAppForSlot(3) }

        dlgBinding.btnSlot1Dpi.setOnClickListener { cycleDpi(1) }
        dlgBinding.btnSlot2Dpi.setOnClickListener { cycleDpi(2) }
        dlgBinding.btnSlot3Dpi.setOnClickListener { cycleDpi(3) }

        dlgBinding.btnClearSlot1.setOnClickListener { tempPkgs[1] = ""; refreshSlotLabels() }
        dlgBinding.btnClearSlot2.setOnClickListener { tempPkgs[2] = ""; refreshSlotLabels() }
        dlgBinding.btnClearSlot3.setOnClickListener { tempPkgs[3] = ""; refreshSlotLabels() }

        dlgBinding.btnClosePipSettings.setOnClickListener { dialog.dismiss() }

        dlgBinding.btnApplyPipSettings.setOnClickListener {
            val selectedMode = when (dlgBinding.rgPipLayout.checkedRadioButtonId) {
                R.id.rbMode2PipFull -> PipLayoutMode.TWO_PIP_FULL
                R.id.rbMode2PipWidget -> PipLayoutMode.TWO_PIP_WIDGET
                R.id.rbMode3PipStacked -> PipLayoutMode.THREE_PIP_STACKED
                R.id.rbMode3PipColumns -> PipLayoutMode.THREE_PIP_COLUMNS
                else -> PipLayoutMode.ONE_PIP_WIDGET
            }
            prefs.pipLayoutMode = selectedMode
            prefs.pipMainRatio = 40 + dlgBinding.seekSplitRatio.progress
            prefs.autoRestorePip = dlgBinding.swAutoRestorePip.isChecked

            for (slot in 1..3) {
                val pkg = tempPkgs[slot].orEmpty()
                prefs.setPipPackage(slot, pkg)
                prefs.setPipDpi(slot, tempDpis[slot] ?: 240)
                if (pkg.isBlank()) {
                    pipHosts[slot]?.clearSlot()
                }
            }

            dialog.dismiss()
            applyPipLayout(restoreApps = true)
            Toast.makeText(
                this,
                "Đã áp dụng bố cục ${selectedMode.visiblePipCount} PiP",
                Toast.LENGTH_SHORT
            ).show()
        }

        dialog.show()
    }

    private fun openInPip(slot: Int, pkg: String, delayMs: Long = 140L) {
        val slotBinding = pipSlotBindings[slot] ?: return
        val host = pipHosts[slot] ?: return

        val appLabel = try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            Toast.makeText(this, "Chưa cài ứng dụng: $pkg", Toast.LENGTH_SHORT).show()
            return
        }

        lastFocusedPipSlot = slot
        prefs.setPipPackage(slot, pkg)
        slotBinding.tvPipAppName.text = appLabel
        slotBinding.tvPipDpi.text = prefs.getPipDpi(slot).toString()

        if (host.isSystemCapable) {
            slotBinding.pipEmptyState.visibility = View.GONE
            slotBinding.pipTextureView.visibility = View.VISIBLE
        }
        host.embedPackage(pkg, prefs.getPipDpi(slot), delayMs)
    }

    private fun getAppLabelOrPackage(pkg: String): String {
        return try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            pkg
        }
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
