package vn.maylauncher.car.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.app.ActivityCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vn.maylauncher.car.MayLauncherApp
import vn.maylauncher.car.R
import vn.maylauncher.car.core.CardImages
import vn.maylauncher.car.core.CrashHandler
import vn.maylauncher.car.core.LunarCalendarUtil
import vn.maylauncher.car.core.PerfProfile
import vn.maylauncher.car.core.PipLayoutMode
import vn.maylauncher.car.core.SystemProbe
import vn.maylauncher.car.databinding.ActivityMainBinding
import vn.maylauncher.car.databinding.DialogPipSettingsBinding
import vn.maylauncher.car.databinding.ViewPipSlotBinding
import vn.maylauncher.car.media.MediaBridge
import vn.maylauncher.car.media.MediaInfo
import vn.maylauncher.car.ota.OtaCheckResult
import vn.maylauncher.car.ota.OtaManager
import vn.maylauncher.car.pip.EmbeddedAppHost
import vn.maylauncher.car.telemetry.GpsSpeedTracker
import vn.maylauncher.car.telemetry.TpmsHub
import vn.maylauncher.car.telemetry.WeatherNow
import vn.maylauncher.car.telemetry.WeatherPlace
import vn.maylauncher.car.telemetry.WeatherSource
import vn.maylauncher.car.ui.glass.Glass
import vn.maylauncher.car.ui.glass.GlassStyle
import vn.maylauncher.car.ui.glass.Wallpapers
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), SettingsPanel.Actions, Dashboard.Actions {

    private lateinit var binding: ActivityMainBinding
    private val appInstance by lazy { application as MayLauncherApp }
    private val prefs by lazy { appInstance.prefs }

    private val pipSlotBindings = mutableMapOf<Int, ViewPipSlotBinding>()
    private val pipHosts = mutableMapOf<Int, EmbeddedAppHost>()
    private var lastFocusedPipSlot = 1

    private lateinit var mediaBridge: MediaBridge
    private lateinit var gpsTracker: GpsSpeedTracker
    private val otaManager by lazy { OtaManager(this) }
    private lateinit var appAdapter: AppDrawerAdapter
    private lateinit var iconLoader: IconLoader
    private lateinit var settingsPanel: SettingsPanel
    private lateinit var controlCenter: ControlCenter
    private lateinit var calendarPopup: CalendarPopup
    private lateinit var dashboard: Dashboard
    /** Cột tiện ích cạnh các khung app. */
    private lateinit var column: Dashboard
    private lateinit var statusStrip: StatusStrip
    private lateinit var dockBar: DockBar
    private val tpms by lazy { TpmsHub(applicationContext) }
    private val weather by lazy { WeatherSource(applicationContext, prefs) }
    private val widgetHost by lazy { AppWidgetHost(applicationContext, WIDGET_HOST_ID) }
    private var pendingWidget = 0
    private var pendingBoard: Dashboard? = null // vùng đang chờ widget hoặc ảnh từ màn khác trả về
    private lateinit var perf: PerfProfile

    private var fullscreenSlot: Int? = null
    private var wallpaperJob: Job? = null
    private var wallpaperKey = ""
    private var appListStale = true
    private var lastBackSentAt = 0L
    private var shownDayKey = -1
    private var timeText = ""
    private var solarDate = ""
    private var lunarDate = ""
    private var gpsFix = false
    private var askedForceResize = false

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            appListStale = true
            iconLoader.clear()
            dockBar.refresh()
            if (binding.appDrawerOverlay.visibility == View.VISIBLE) loadInstalledApps()
        }
    }

    private var pickingPipSlot: Int? = null
    private var onPickedFromSettingsCallback: ((String) -> Unit)? = null

    // Live workspace layout state
    private var mainRatioFloat = 0.55f
    private var subRatioFloat = 0.50f
    private var slotOrder = mutableListOf(1, 2, 3)
    private var swapWidgetSide = false
    private var lastWorkspaceW = 0
    private var lastWorkspaceH = 0

    private val dpiSteps = listOf(160, 200, 240, 280, 320)
    private val clockHandler = Handler(Looper.getMainLooper())
    private val hudHideRunnable = Runnable { binding.tvResizeHud.visibility = View.GONE }
    private var timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dateFormat = SimpleDateFormat("EEEE, dd/MM/yyyy", Locale("vi", "VN"))

    private val clockTick = object : Runnable {
        override fun run() {
            updateClockAndCalendar()
            // Thức dậy đúng lúc sang phút mới thay vì 10 giây một lần
            clockHandler.postDelayed(this, 60_000L - System.currentTimeMillis() % 60_000L + 30L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        perf = PerfProfile.resolve(this, prefs)
        iconLoader = IconLoader(this, lifecycleScope, perf.iconCacheKb)
        settingsPanel = SettingsPanel(binding.settingsOverlay, prefs, this)
        calendarPopup = CalendarPopup(binding.calendarOverlay)
        dashboard = Dashboard(
            Dashboard.Zone.SCREEN, binding.dashboardOverlay, binding.pickerOverlay, prefs, tpms, lifecycleScope, this
        )
        column = Dashboard(
            Dashboard.Zone.COLUMN, binding.columnBoard, binding.pickerOverlay, prefs, tpms, lifecycleScope, this
        )
        statusStrip = StatusStrip(this, onTime = { calendarPopup.open(it) }, onNetwork = { controlCenter.openWifi() })
        dockBar = DockBar(
            binding.rvDock, prefs,
            icons = { iconLoader },
            onClick = { onDockClick(it) },
            onOptions = { showDockOptions(it) },
            onAdd = { showDockAdd() }
        )
        applyDockPosition()
        controlCenter = ControlCenter(
            binding.controlOverlay,
            hasNotificationAccess = { mediaBridge.hasNotificationAccess() },
            openNotificationAccess = { openNotificationAccess() }
        )
        window.setBackgroundDrawable(null) // rootContainer đã vẽ kín nền, bỏ một lớp vẽ thừa
        applyAppearance()
        registerReceiver(packageReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        })

        loadWorkspacePrefs()
        setupImmersiveMode()
        setupMultiPipSlots()
        setupWorkspaceDividers()
        setupMediaWidget()
        setupGpsTracker()
        setupAppDrawer()
        updateClockAndCalendar()

        binding.workspaceContainer.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            val w = right - left
            val h = bottom - top
            if (w > 0 && h > 0 && (w != lastWorkspaceW || h != lastWorkspaceH)) {
                lastWorkspaceW = w
                lastWorkspaceH = h
                // Đang giữa lượt layout nên phải hoãn, nếu không yêu cầu đổi cỡ sẽ bị bỏ qua
                binding.workspaceContainer.post { layoutWorkspace(syncVirtualDisplays = true) }
            }
        }

        binding.workspaceContainer.post {
            applyPipLayout(restoreApps = prefs.autoRestorePip && !CrashHandler.crashedRecently(this))
        }
    }

    override fun onResume() {
        super.onResume()
        setupImmersiveMode()
        clockHandler.removeCallbacks(clockTick)
        clockHandler.post(clockTick)
        mediaBridge.start()
        dashboard.onAccessChanged()
        column.onAccessChanged()
        gpsTracker.start(perf.gpsIntervalMs)
    }

    override fun onStart() {
        super.onStart()
        if (Dashboard.hasWidgets(prefs)) runCatching { widgetHost.startListening() }
        // Đầu thu lốp là phần phụ: có lỗi cũng không được làm hỏng launcher
        runCatching { updateTpmsPower() }.onFailure { Log.w("MayLauncher", "TPMS start failed", it) }
        dashboard.refreshWeather()
        column.refreshWeather()
        statusStrip.start()
    }

    override fun onStop() {
        super.onStop()
        statusStrip.stop()
        runCatching { widgetHost.stopListening() }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) iconLoader.clear()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Bấm phím Home của xe: đóng các lớp phủ, về màn chính
        closeAppDrawer()
        settingsPanel.close()
        controlCenter.close()
        calendarPopup.close()
        dashboard.stopEditing()
        column.stopEditing()
        exitPaneFullscreen()
    }

    override fun onPause() {
        super.onPause()
        clockHandler.removeCallbacks(clockTick)
        mediaBridge.stop()
        gpsTracker.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        clockHandler.removeCallbacks(hudHideRunnable)
        controlCenter.close()
        dashboard.close()
        column.close()
        tpms.stop()
        runCatching { unregisterReceiver(packageReceiver) }
        pipHosts.values.forEach { it.destroy() }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (calendarPopup.isOpen) {
            calendarPopup.close()
            return
        }
        if (controlCenter.isOpen) {
            controlCenter.close()
            return
        }
        if (binding.appDrawerOverlay.visibility == View.VISIBLE) {
            closeAppDrawer()
            return
        }
        if (settingsPanel.isOpen) {
            settingsPanel.close()
            return
        }
        if (dashboard.isOpen) {
            if (!dashboard.onBack()) closeDashboard()
            return
        }
        if (column.isOpen && column.onBack()) return
        // Phím Back vừa gửi vào khung có thể dội ngược lại launcher trên Android 9
        if (SystemClock.uptimeMillis() - lastBackSentAt < 600L) return
        if (fullscreenSlot != null) {
            exitPaneFullscreen()
            return
        }
        sendBackToSlot(lastFocusedPipSlot)
    }

    private fun sendBackToSlot(slot: Int) {
        lastFocusedPipSlot = slot
        lastBackSentAt = SystemClock.uptimeMillis()
        pipHosts[slot]?.sendBackKey()
    }

    // ---------------------------------------------------------------- Giao diện kính

    private fun applyAppearance() {
        Glass.rich = perf.richGlass
        Glass.depth = prefs.glassDepth / 100f
        timeFormat = SimpleDateFormat(if (prefs.use24Hour) "HH:mm" else "h:mm", Locale.getDefault())

        binding.leftDock.background = Glass.surface(binding.leftDock, GlassStyle.DOCK, 22f)
        binding.statusBar.background = Glass.surface(binding.statusBar, GlassStyle.DOCK, 18f)
        binding.appDrawerOverlay.background = Glass.surface(binding.appDrawerOverlay, GlassStyle.PANEL, 28f)
        binding.tvResizeHud.background = Glass.surface(binding.tvResizeHud, GlassStyle.PANEL, 24f)
        dockBar.refresh()
        binding.btnCloseDrawer.background = Glass.button(this)

        for (slot in listOf(binding.pipSlot1, binding.pipSlot2, binding.pipSlot3)) {
            if (slot.root !== fullscreenSlot?.let { slotRoot(it) }) {
                slot.root.background = Glass.surface(slot.root, GlassStyle.CARD, 22f)
            }
            slot.btnPipBack.background = Glass.button(this, radiusDp = 14f)
            slot.btnPipFullscreen.background = Glass.button(this, radiusDp = 14f)
            slot.btnPipExitFull.background = Glass.plain(this, GlassStyle.PANEL, 24f)
            slot.pipCorners.frame = slot.root
            slot.pipCorners.backdrop = binding.rootContainer
            slot.pipCorners.invalidate()
        }
        // Các ô app tạo lại với kính mới
        binding.rvApps.recycledViewPool.clear()
        binding.rvApps.adapter = binding.rvApps.adapter
        applyWallpaper()
    }

    private fun applyWallpaper() {
        val dm = resources.displayMetrics
        val key = "${prefs.wallpaperId}/${dm.widthPixels}x${dm.heightPixels}"
        if (key == wallpaperKey) return
        wallpaperKey = key
        wallpaperJob?.cancel()
        wallpaperJob = lifecycleScope.launch {
            val id = prefs.wallpaperId
            val w = dm.widthPixels
            val h = dm.heightPixels
            val loaded = withContext(Dispatchers.Default) {
                runCatching { Wallpapers.load(applicationContext, id, w, h) }.getOrNull()
            } ?: return@launch
            Glass.setFrost(loaded.frost, w, h)
            binding.rootContainer.background = BitmapDrawable(resources, loaded.sharp)
            redrawGlass()
            column.refresh()
            if (dashboard.isOpen) reopenDashboard()
        }
    }

    /** Vẽ lại các mặt kính khi nền hoặc vị trí của chúng đổi, để phần nhoè khớp với ảnh nền. */
    private fun redrawGlass() {
        listOf(
            binding.leftDock, binding.statusBar, binding.appDrawerOverlay,
            binding.pipSlot1.root, binding.pipSlot2.root, binding.pipSlot3.root,
            binding.pipSlot1.pipCorners, binding.pipSlot2.pipCorners, binding.pipSlot3.pipCorners
        ).forEach { it.invalidate() }
        column.redraw()
        if (settingsPanel.isOpen) binding.settingsOverlay.getChildAt(0)?.invalidate()
    }

    // ---------------------------------------------------------------- Phóng to một khung PiP

    /** Phóng khung ra toàn màn hình ngay trong launcher; app không bị chuyển màn nên video chạy tiếp. */
    private fun enterPaneFullscreen(slot: Int) {
        if (fullscreenSlot != null) return
        if (pipHosts[slot]?.isSystemCapable != true) {
            pipHosts[slot]?.openOnMainScreen()
            return
        }
        val pane = pipSlotBindings[slot] ?: return
        fullscreenSlot = slot
        lastFocusedPipSlot = slot
        pane.pipHeader.visibility = View.GONE
        pane.btnPipExitFull.visibility = View.VISIBLE
        pane.root.setPadding(0, 0, 0, 0)
        pane.root.background = null
        (pane.pipViewportContainer.layoutParams as ViewGroup.MarginLayoutParams).topMargin = 0
        pane.pipCorners.visibility = View.GONE
        binding.leftDock.visibility = View.GONE
        binding.statusBar.visibility = View.GONE
        binding.rootContainer.setPadding(0, 0, 0, 0)
        layoutWorkspace(syncVirtualDisplays = true)
    }

    private fun exitPaneFullscreen() {
        val slot = fullscreenSlot ?: return
        val pane = pipSlotBindings[slot] ?: return
        fullscreenSlot = null
        val pad = dpToPx(4)
        pane.pipHeader.visibility = View.VISIBLE
        pane.btnPipExitFull.visibility = View.GONE
        pane.root.setPadding(pad, pad, pad, pad)
        pane.root.background = Glass.surface(pane.root, GlassStyle.CARD, 22f)
        (pane.pipViewportContainer.layoutParams as ViewGroup.MarginLayoutParams).topMargin = dpToPx(4)
        pane.pipCorners.visibility = View.VISIBLE
        val rootPad = dpToPx(8)
        binding.rootContainer.setPadding(rootPad, rootPad, rootPad, rootPad)
        binding.leftDock.visibility = View.VISIBLE
        binding.statusBar.visibility = if (prefs.statusPlace == "top") View.VISIBLE else View.GONE
        layoutWorkspace(syncVirtualDisplays = true)
    }

    private fun loadWorkspacePrefs() {
        mainRatioFloat = prefs.pipMainRatio / 100f
        subRatioFloat = prefs.pipSubRatio / 100f
        slotOrder = prefs.pipSlotOrder.toMutableList()
        swapWidgetSide = prefs.swapWidgetSide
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

        val lockOrient = prefs.lockPipOrientation
        for (slot in 1..3) {
            val slotBinding = pipSlotBindings[slot] ?: continue
            val host = EmbeddedAppHost(
                this, slot, slotBinding.pipSurface,
                isForceResizeActive = { isForceResizeActive() },
                onNeedsForceResize = { askForceResize() }
            ) { status ->
                runOnUiThread {
                    slotBinding.pipSurface.visibility = View.GONE
                    slotBinding.pipEmptyState.visibility = View.VISIBLE
                    slotBinding.tvPipModeHint.text = status
                    slotBinding.tvPipModeHint.visibility = View.VISIBLE
                }
            }
            host.setOrientationLock(lockOrient)
            host.setRenderScale(perf.renderScale)
            host.pauseWhenHidden = prefs.suspendWhenHidden
            host.autoFit = prefs.autoFitDpi
            pipHosts[slot] = host

            slotBinding.tvPipAppName.setOnClickListener {
                lastFocusedPipSlot = slot
                showAppDrawer(pickSlot = slot)
            }
            slotBinding.btnQuickPickPipApp.setOnClickListener {
                lastFocusedPipSlot = slot
                showAppDrawer(pickSlot = slot)
            }
            slotBinding.btnPipBack.setOnClickListener { sendBackToSlot(slot) }
            slotBinding.btnPipFullscreen.setOnClickListener { enterPaneFullscreen(slot) }
            slotBinding.btnPipFullscreen.setOnLongClickListener {
                host.openOnMainScreen()
                true
            }
            slotBinding.btnPipExitFull.setOnClickListener { exitPaneFullscreen() }
        }
    }

    /**
     * Interactive middle divider bars:
     * - Drag smoothly to resize panels (25% .. 75%)
     * - Quick tap on divider / swap icon to swap the two adjacent PiP or Widget positions without restarting apps!
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun setupWorkspaceDividers() {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop

        // 1. Main Vertical Divider
        var mainDownX = 0f
        var mainStartRatio = 0.55f
        var mainDragging = false

        binding.dividerMain.setOnTouchListener { _, event ->
            val mode = prefs.pipLayoutMode
            val divPx = dpToPx(16)
            val usableW = (binding.workspaceContainer.width - if (isThreeColumnMode(mode)) 2 * divPx else divPx)
                .coerceAtLeast(1)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    mainDownX = event.rawX
                    mainStartRatio = mainRatioFloat
                    mainDragging = false
                    binding.dividerMainPill.setBackgroundResource(R.drawable.bg_divider_pill_active)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - mainDownX
                    if (!mainDragging && abs(dx) > touchSlop) {
                        mainDragging = true
                        setAllHostsDragging(true)
                    }
                    if (mainDragging) {
                        val minR = if (isThreeColumnMode(mode)) 0.22f else 0.25f
                        val maxR = if (isThreeColumnMode(mode)) 0.58f else 0.75f
                        mainRatioFloat = (mainStartRatio + dx / usableW.toFloat()).coerceIn(minR, maxR)
                        layoutWorkspace(syncVirtualDisplays = false)
                        val p = (mainRatioFloat * 100f).roundToInt()
                        showResizeHud("$p%  |  ${100 - p}%", autoHide = false)
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    binding.dividerMainPill.setBackgroundResource(R.drawable.bg_divider_pill)
                    if (mainDragging) {
                        mainDragging = false
                        prefs.pipMainRatio = (mainRatioFloat * 100f).roundToInt()
                        setAllHostsDragging(false)
                        layoutWorkspace(syncVirtualDisplays = true)
                        hideResizeHudDelayed(500L)
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        // Quick Tap -> Swap adjacent sides instantaneously!
                        handleMainDividerSwap()
                    }
                    true
                }

                else -> false
            }
        }

        // 2. Sub Divider (Horizontal in 3-PiP Stacked; Vertical in 3-PiP Columns & 2-PiP + Widget)
        var subDownCoord = 0f
        var subStartRatio = 0.50f
        var subDragging = false

        binding.dividerSub.setOnTouchListener { _, event ->
            val mode = prefs.pipLayoutMode
            val isHorizontalBar = (mode == PipLayoutMode.THREE_PIP_STACKED)
            val divPx = dpToPx(16)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    subDownCoord = if (isHorizontalBar) event.rawY else event.rawX
                    subStartRatio = subRatioFloat
                    subDragging = false
                    binding.dividerSubPill.setBackgroundResource(R.drawable.bg_divider_pill_active)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val cur = if (isHorizontalBar) event.rawY else event.rawX
                    val delta = cur - subDownCoord
                    if (!subDragging && abs(delta) > touchSlop) {
                        subDragging = true
                        setAllHostsDragging(true)
                    }
                    if (subDragging) {
                        val span = if (isHorizontalBar) {
                            (binding.workspaceContainer.height - divPx).coerceAtLeast(1)
                        } else {
                            val totalUsableW = (binding.workspaceContainer.width - 2 * divPx).coerceAtLeast(1)
                            (totalUsableW * (1f - mainRatioFloat)).toInt().coerceAtLeast(1)
                        }
                        subRatioFloat = (subStartRatio + delta / span.toFloat()).coerceIn(0.25f, 0.75f)
                        layoutWorkspace(syncVirtualDisplays = false)
                        val p = (subRatioFloat * 100f).roundToInt()
                        showResizeHud("$p%  |  ${100 - p}%", autoHide = false)
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    binding.dividerSubPill.setBackgroundResource(R.drawable.bg_divider_pill)
                    if (subDragging) {
                        subDragging = false
                        prefs.pipSubRatio = (subRatioFloat * 100f).roundToInt()
                        setAllHostsDragging(false)
                        layoutWorkspace(syncVirtualDisplays = true)
                        hideResizeHudDelayed(500L)
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        handleSubDividerSwap()
                    }
                    true
                }

                else -> false
            }
        }
    }

    private fun handleMainDividerSwap() {
        val mode = prefs.pipLayoutMode
        when (mode) {
            PipLayoutMode.ONE_PIP_WIDGET -> {
                swapWidgetSide = !swapWidgetSide
                prefs.swapWidgetSide = swapWidgetSide
                layoutWorkspace(syncVirtualDisplays = true)
                showResizeHud(if (swapWidgetSide) "Widget ⇄ PiP ${slotOrder[0]}" else "PiP ${slotOrder[0]} ⇄ Widget", autoHide = true)
            }
            PipLayoutMode.TWO_PIP_FULL,
            PipLayoutMode.TWO_PIP_WIDGET,
            PipLayoutMode.THREE_PIP_STACKED,
            PipLayoutMode.THREE_PIP_COLUMNS -> {
                val a = slotOrder[0]
                val b = slotOrder[1]
                slotOrder[0] = b
                slotOrder[1] = a
                prefs.pipSlotOrder = slotOrder
                layoutWorkspace(syncVirtualDisplays = true)
                showResizeHud("Đổi vị trí: PiP $b ⇄ PiP $a", autoHide = true)
            }
        }
    }

    private fun handleSubDividerSwap() {
        val mode = prefs.pipLayoutMode
        when (mode) {
            PipLayoutMode.TWO_PIP_WIDGET -> {
                swapWidgetSide = !swapWidgetSide
                prefs.swapWidgetSide = swapWidgetSide
                layoutWorkspace(syncVirtualDisplays = true)
                showResizeHud(if (swapWidgetSide) "Widget ⇄ PiP ${slotOrder[1]}" else "PiP ${slotOrder[1]} ⇄ Widget", autoHide = true)
            }
            PipLayoutMode.THREE_PIP_STACKED,
            PipLayoutMode.THREE_PIP_COLUMNS -> {
                val b = slotOrder[1]
                val c = slotOrder[2]
                slotOrder[1] = c
                slotOrder[2] = b
                prefs.pipSlotOrder = slotOrder
                layoutWorkspace(syncVirtualDisplays = true)
                showResizeHud("Đổi vị trí: PiP $c ⇄ PiP $b", autoHide = true)
            }
            else -> Unit
        }
    }

    private fun setAllHostsDragging(dragging: Boolean) {
        pipHosts.values.forEach { it.setDragging(dragging) }
    }

    private fun showResizeHud(text: String, autoHide: Boolean) {
        clockHandler.removeCallbacks(hudHideRunnable)
        binding.tvResizeHud.text = text
        binding.tvResizeHud.visibility = View.VISIBLE
        if (autoHide) {
            clockHandler.postDelayed(hudHideRunnable, 1100L)
        }
    }

    private fun hideResizeHudDelayed(delayMs: Long) {
        clockHandler.removeCallbacks(hudHideRunnable)
        clockHandler.postDelayed(hudHideRunnable, delayMs)
    }

    private fun isThreeColumnMode(mode: PipLayoutMode): Boolean =
        mode == PipLayoutMode.TWO_PIP_WIDGET || mode == PipLayoutMode.THREE_PIP_COLUMNS

    private fun slotRoot(slotId: Int): View = when (slotId) {
        1 -> binding.pipSlot1.root
        2 -> binding.pipSlot2.root
        else -> binding.pipSlot3.root
    }

    private fun placeView(v: View, x: Int, y: Int, w: Int, h: Int) {
        v.visibility = View.VISIBLE
        val lp = (v.layoutParams as? FrameLayout.LayoutParams) ?: FrameLayout.LayoutParams(w, h)
        lp.width = w.coerceAtLeast(1)
        lp.height = h.coerceAtLeast(1)
        lp.leftMargin = x
        lp.topMargin = y
        v.layoutParams = lp
    }

    private fun configureSubDividerOrientation(horizontalBar: Boolean) {
        val pillLp = binding.dividerSubPill.layoutParams as FrameLayout.LayoutParams
        if (horizontalBar) {
            pillLp.width = dpToPx(84)
            pillLp.height = dpToPx(5)
            binding.ivDividerSubSwap.setImageResource(R.drawable.ic_swap_vert)
        } else {
            pillLp.width = dpToPx(5)
            pillLp.height = dpToPx(84)
            binding.ivDividerSubSwap.setImageResource(R.drawable.ic_swap_horiz)
        }
        binding.dividerSubPill.layoutParams = pillLp
    }

    /**
     * Positions all visible PiP frames, Widget Column, and interactive Dividers using FrameLayout margins.
     * Because views are never detached, swapping or resizing keeps YouTube & Maps running seamlessly!
     */
    private fun layoutWorkspace(syncVirtualDisplays: Boolean) {
        val w = binding.workspaceContainer.width
        val h = binding.workspaceContainer.height
        if (w <= 0 || h <= 0) return

        fullscreenSlot?.let { slot ->
            for (id in 1..3) if (id != slot && slotRoot(id).visibility == View.VISIBLE) {
                slotRoot(id).visibility = View.INVISIBLE
            }
            binding.rightColumn.visibility = View.GONE
            binding.dividerMain.visibility = View.GONE
            binding.dividerSub.visibility = View.GONE
            placeView(slotRoot(slot), 0, 0, w, h)
            if (syncVirtualDisplays) binding.workspaceContainer.post { pipHosts[slot]?.syncSize() }
            return
        }

        val mode = prefs.pipLayoutMode
        val div = dpToPx(16)

        val v0 = slotRoot(slotOrder[0])
        val v1 = slotRoot(slotOrder[1])
        val v2 = slotRoot(slotOrder[2])
        val widgetView = binding.rightColumn

        when (mode) {
            PipLayoutMode.ONE_PIP_WIDGET -> {
                val usableW = (w - div).coerceAtLeast(1)
                val leftW = (usableW * mainRatioFloat.coerceIn(0.25f, 0.75f)).roundToInt()
                val rightW = (usableW - leftW).coerceAtLeast(1)

                if (!swapWidgetSide) {
                    placeView(v0, 0, 0, leftW, h)
                    placeView(widgetView, leftW + div, 0, rightW, h)
                } else {
                    placeView(widgetView, 0, 0, leftW, h)
                    placeView(v0, leftW + div, 0, rightW, h)
                }
                placeView(binding.dividerMain, leftW, 0, div, h)
                v1.visibility = View.GONE
                v2.visibility = View.GONE
                binding.dividerSub.visibility = View.GONE
            }

            PipLayoutMode.TWO_PIP_FULL -> {
                val usableW = (w - div).coerceAtLeast(1)
                val leftW = (usableW * mainRatioFloat.coerceIn(0.25f, 0.75f)).roundToInt()
                val rightW = (usableW - leftW).coerceAtLeast(1)

                placeView(v0, 0, 0, leftW, h)
                placeView(binding.dividerMain, leftW, 0, div, h)
                placeView(v1, leftW + div, 0, rightW, h)

                v2.visibility = View.GONE
                widgetView.visibility = View.GONE
                binding.dividerSub.visibility = View.GONE
            }

            PipLayoutMode.TWO_PIP_WIDGET -> {
                val usableW = (w - 2 * div).coerceAtLeast(1)
                val col1W = (usableW * mainRatioFloat.coerceIn(0.22f, 0.58f)).roundToInt()
                val remW = (usableW - col1W).coerceAtLeast(1)
                val col2W = (remW * subRatioFloat.coerceIn(0.25f, 0.75f)).roundToInt()
                val col3W = (remW - col2W).coerceAtLeast(1)

                placeView(v0, 0, 0, col1W, h)
                placeView(binding.dividerMain, col1W, 0, div, h)
                configureSubDividerOrientation(horizontalBar = false)

                if (!swapWidgetSide) {
                    placeView(v1, col1W + div, 0, col2W, h)
                    placeView(binding.dividerSub, col1W + div + col2W, 0, div, h)
                    placeView(widgetView, col1W + 2 * div + col2W, 0, col3W, h)
                } else {
                    placeView(widgetView, col1W + div, 0, col2W, h)
                    placeView(binding.dividerSub, col1W + div + col2W, 0, div, h)
                    placeView(v1, col1W + 2 * div + col2W, 0, col3W, h)
                }
                v2.visibility = View.GONE
            }

            PipLayoutMode.THREE_PIP_STACKED -> {
                val usableW = (w - div).coerceAtLeast(1)
                val leftW = (usableW * mainRatioFloat.coerceIn(0.25f, 0.75f)).roundToInt()
                val rightW = (usableW - leftW).coerceAtLeast(1)

                val usableH = (h - div).coerceAtLeast(1)
                val topH = (usableH * subRatioFloat.coerceIn(0.25f, 0.75f)).roundToInt()
                val botH = (usableH - topH).coerceAtLeast(1)

                placeView(v0, 0, 0, leftW, h)
                placeView(binding.dividerMain, leftW, 0, div, h)

                configureSubDividerOrientation(horizontalBar = true)
                placeView(v1, leftW + div, 0, rightW, topH)
                placeView(binding.dividerSub, leftW + div, topH, rightW, div)
                placeView(v2, leftW + div, topH + div, rightW, botH)

                widgetView.visibility = View.GONE
            }

            PipLayoutMode.THREE_PIP_COLUMNS -> {
                val usableW = (w - 2 * div).coerceAtLeast(1)
                val col1W = (usableW * mainRatioFloat.coerceIn(0.22f, 0.58f)).roundToInt()
                val remW = (usableW - col1W).coerceAtLeast(1)
                val col2W = (remW * subRatioFloat.coerceIn(0.25f, 0.75f)).roundToInt()
                val col3W = (remW - col2W).coerceAtLeast(1)

                placeView(v0, 0, 0, col1W, h)
                placeView(binding.dividerMain, col1W, 0, div, h)
                placeView(v1, col1W + div, 0, col2W, h)
                configureSubDividerOrientation(horizontalBar = false)
                placeView(binding.dividerSub, col1W + div + col2W, 0, div, h)
                placeView(v2, col1W + 2 * div + col2W, 0, col3W, h)

                widgetView.visibility = View.GONE
            }
        }

        if (mode.showWidgets) {
            val lp = widgetView.layoutParams
            if (column.isOpen) column.resize(lp.width, lp.height) else column.open(lp.width, lp.height)
        } else if (column.isOpen) {
            column.close()
        }

        if (syncVirtualDisplays) {
            binding.workspaceContainer.post {
                val activeSlots = slotOrder.take(mode.visiblePipCount).toSet()
                for (slot in activeSlots) {
                    pipHosts[slot]?.syncSize()
                }
                redrawGlass()
            }
        }
    }

    private fun applyPipLayout(restoreApps: Boolean) {
        loadWorkspacePrefs()
        val mode = prefs.pipLayoutMode
        val activeSlots = slotOrder.take(mode.visiblePipCount).toSet()
        val lockOrient = prefs.lockPipOrientation

        layoutWorkspace(syncVirtualDisplays = true)

        var staggerIdx = 0
        for (slot in slotOrder) {
            val host = pipHosts[slot]
            host?.setOrientationLock(lockOrient)
            if (slot !in activeSlots) {
                host?.release()
            } else {
                val slotBinding = pipSlotBindings[slot]
                val pkg = prefs.getPipPackage(slot)
                if (pkg.isBlank()) {
                    slotBinding?.tvPipAppName?.text = ""
                    slotBinding?.pipEmptyState?.visibility = View.VISIBLE
                    slotBinding?.pipSurface?.visibility = View.GONE
                } else if (host?.isRunning(pkg) == true) {
                    // Đang chạy sẵn: chỉ cập nhật, không mở lại
                    slotBinding?.tvPipAppName?.text = getAppLabelOrPackage(pkg)
                    host.updateDpi(prefs.getPipDpi(slot))
                } else if (restoreApps && host?.isSystemCapable == true) {
                    // Mở lần lượt để máy yếu không phải khởi động nhiều app cùng lúc
                    openInPip(slot, pkg, delayMs = 220L + staggerIdx * perf.restoreGapMs)
                    staggerIdx++
                } else {
                    slotBinding?.tvPipAppName?.text = getAppLabelOrPackage(pkg)
                }
            }
        }
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    // ---------------------------------------------------------------- Dock

    private fun onDockClick(item: String) {
        if (item.startsWith(DockBar.APP)) {
            closeAppDrawer()
            openApp(item.removePrefix(DockBar.APP))
            return
        }
        when (DockButton.of(item)) {
            DockButton.MAP -> {
                closeAppDrawer()
                openApp(prefs.mapPackage)
            }
            DockButton.MUSIC -> {
                closeAppDrawer()
                openApp(prefs.musicPackage)
            }
            DockButton.CAR -> {
                closeAppDrawer()
                if (prefs.carInfoPackage.isNotBlank()) openApp(prefs.carInfoPackage) else chooseDockApp(DockButton.CAR)
            }
            DockButton.APPS ->
                if (binding.appDrawerOverlay.visibility == View.VISIBLE) closeAppDrawer() else showAppDrawer(pickSlot = null)
            DockButton.LAYOUT -> {
                closeAppDrawer()
                openPipLayout()
            }
            DockButton.SCREEN -> {
                val covered = binding.appDrawerOverlay.visibility == View.VISIBLE || settingsPanel.isOpen
                closeAppDrawer()
                settingsPanel.close()
                if (!dashboard.isOpen) openDashboard() else if (!covered) closeDashboard()
            }
            DockButton.CONTROLS -> controlCenter.toggle()
            DockButton.SETTINGS -> {
                closeAppDrawer()
                if (settingsPanel.isOpen) settingsPanel.close() else settingsPanel.open()
            }
            null -> Unit
        }
    }

    /** Đổi ứng dụng cho nút Bản đồ, Nhạc hoặc Xe. */
    private fun chooseDockApp(button: DockButton) {
        showAppDrawer(pickSlot = null) { pkg ->
            when (button) {
                DockButton.MAP -> prefs.mapPackage = pkg
                DockButton.MUSIC -> prefs.musicPackage = pkg
                else -> prefs.carInfoPackage = pkg
            }
            openApp(pkg)
        }
        binding.tvDrawerTitle.text = "Chọn ứng dụng cho nút ${button.label}"
    }

    private fun showDockOptions(item: String) {
        val button = DockButton.of(item)
        val options = ArrayList<Pair<String, () -> Unit>>()
        if (button != null && button in listOf(DockButton.MAP, DockButton.MUSIC, DockButton.CAR)) {
            options.add("Đổi ứng dụng" to { chooseDockApp(button) })
        }
        if (button == DockButton.SCREEN) options.add("Sắp xếp màn phụ" to { arrangeDashboard() })
        // Giữ lại nút Cài đặt để luôn có đường vào chỉnh launcher
        if (button != DockButton.SETTINGS) options.add("Gỡ khỏi dock" to { dockBar.remove(item) })
        options.add(moveDockOption())
        showOptions(button?.label ?: getAppLabelOrPackage(item.removePrefix(DockBar.APP)), options)
    }

    private fun showDockAdd() {
        val options = ArrayList<Pair<String, () -> Unit>>()
        options.add("Ứng dụng..." to {
            showAppDrawer(pickSlot = null) { pkg -> dockBar.add(DockBar.APP + pkg) }
            binding.tvDrawerTitle.text = "Chọn ứng dụng thêm vào dock"
        })
        for (button in DockButton.values()) {
            if (!dockBar.contains(button.id)) options.add(button.label to { dockBar.add(button.id) })
        }
        options.add(moveDockOption())
        showOptions("Thêm nút vào dock", options)
    }

    private fun moveDockOption(): Pair<String, () -> Unit> =
        (if (prefs.dockAtBottom) "Chuyển dock sang trái" else "Chuyển dock xuống dưới") to {
            prefs.dockAtBottom = !prefs.dockAtBottom
            onDockMoved()
        }

    private fun showOptions(title: String, options: List<Pair<String, () -> Unit>>) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(options.map { it.first }.toTypedArray()) { _, i -> options[i].second() }
            .show()
    }

    override fun onDockMoved() {
        applyDockPosition()
        // Đợi bố cục mới có kích thước rồi mới dựng lại màn phụ và kính
        binding.workspaceContainer.postDelayed({
            if (dashboard.isOpen) reopenDashboard()
            redrawGlass()
        }, 80L)
    }

    /** Dock đứng bên trái, hoặc nằm ngang phía dưới để khung app dùng trọn chiều ngang màn hình. */
    private fun applyDockPosition() {
        val bottom = prefs.dockAtBottom
        val parent = ConstraintLayout.LayoutParams.PARENT_ID
        val none = ConstraintLayout.LayoutParams.UNSET
        val gap = dpToPx(8)

        val dockLp = binding.leftDock.layoutParams as ConstraintLayout.LayoutParams
        dockLp.width = if (bottom) 0 else dpToPx(76)
        dockLp.height = if (bottom) dpToPx(76) else 0
        dockLp.startToStart = parent
        dockLp.endToEnd = if (bottom) parent else none
        dockLp.topToTop = if (bottom) none else parent
        dockLp.bottomToBottom = parent
        binding.leftDock.layoutParams = dockLp
        binding.leftDock.orientation = if (bottom) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        binding.leftDock.gravity = if (bottom) Gravity.CENTER_VERTICAL else Gravity.CENTER_HORIZONTAL
        val long = dpToPx(10)
        val short = dpToPx(4)
        binding.leftDock.setPadding(
            if (bottom) long else short, if (bottom) short else long,
            if (bottom) long else short, if (bottom) short else long
        )
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        binding.dockHolder.layoutParams =
            if (bottom) LinearLayout.LayoutParams(0, match, 1f) else LinearLayout.LayoutParams(match, 0, 1f)
        dockBar.setHorizontal(bottom)

        val onTop = prefs.statusPlace == "top"
        val inDock = prefs.statusPlace == "dock"
        binding.dockStatus.removeAllViews()
        binding.statusBar.removeAllViews()
        binding.dockStatus.visibility = if (inDock) View.VISIBLE else View.GONE
        binding.statusBar.visibility = if (onTop) View.VISIBLE else View.GONE
        if (inDock) {
            // Dock dọc: ở trên cùng. Dock ngang: ở cuối bên phải
            binding.leftDock.removeView(binding.dockStatus)
            binding.leftDock.addView(binding.dockStatus, if (bottom) binding.leftDock.childCount else 0)
            binding.dockStatus.addView(statusStrip.build(vertical = !bottom))
        }
        if (onTop) {
            binding.statusBar.addView(
                statusStrip.build(vertical = false), FrameLayout.LayoutParams(match, match)
            )
            val barLp = binding.statusBar.layoutParams as ConstraintLayout.LayoutParams
            barLp.startToStart = if (bottom) parent else none
            barLp.startToEnd = if (bottom) none else binding.leftDock.id
            barLp.marginStart = if (bottom) 0 else gap
            barLp.goneStartMargin = 0
            binding.statusBar.layoutParams = barLp
        }

        for (view in listOf<View>(
            binding.workspaceContainer, binding.dashboardOverlay, binding.appDrawerOverlay, binding.settingsOverlay,
            binding.pickerOverlay
        )) {
            val lp = view.layoutParams as ConstraintLayout.LayoutParams
            lp.startToStart = if (bottom) parent else none
            lp.startToEnd = if (bottom) none else binding.leftDock.id
            lp.bottomToBottom = if (bottom) none else parent
            lp.bottomToTop = if (bottom) binding.leftDock.id else none
            lp.marginStart = if (bottom) 0 else gap
            lp.bottomMargin = if (bottom) gap else 0
            lp.goneStartMargin = 0
            lp.goneBottomMargin = 0
            lp.topToTop = if (onTop) none else parent
            lp.topToBottom = if (onTop) binding.statusBar.id else none
            lp.topMargin = if (onTop) gap else 0
            lp.goneTopMargin = 0
            view.layoutParams = lp
        }
    }

    private fun setupMediaWidget() {
        mediaBridge = MediaBridge(this) { info ->
            runOnUiThread {
                dashboard.onMedia(info)
                column.onMedia(info)
            }
        }
    }

    private fun setupGpsTracker() {
        gpsTracker = GpsSpeedTracker(this) { kmh, hasFix ->
            runOnUiThread {
                gpsFix = hasFix
                dashboard.onSpeed(kmh, hasFix)
                column.onSpeed(kmh, hasFix)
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
            icons = iconLoader,
            onClick = { app ->
                val targetSlot = pickingPipSlot
                val callback = onPickedFromSettingsCallback
                closeAppDrawer()
                when {
                    callback != null -> callback(app.packageName)
                    targetSlot != null -> openInPip(targetSlot, app.packageName)
                    else -> openApp(app.packageName)
                }
            },
            onLongClick = { app -> showPinOptionsDialog(app) }
        )
        val columns = (resources.displayMetrics.widthPixels / dpToPx(124)).coerceIn(4, 12)
        binding.rvApps.layoutManager = GridLayoutManager(this, columns)
        binding.rvApps.setHasFixedSize(true)
        binding.rvApps.adapter = appAdapter
        binding.btnCloseDrawer.setOnClickListener { closeAppDrawer() }
    }

    private fun showAppDrawer(pickSlot: Int?, onPicked: ((String) -> Unit)? = null) {
        settingsPanel.close()
        pickingPipSlot = pickSlot
        onPickedFromSettingsCallback = onPicked
        binding.tvDrawerTitle.text = if (pickSlot != null) {
            "Chọn ứng dụng cho khung $pickSlot"
        } else {
            getString(R.string.all_apps)
        }
        binding.appDrawerOverlay.visibility = View.VISIBLE
        if (appListStale) loadInstalledApps()
    }

    private fun closeAppDrawer() {
        pickingPipSlot = null
        onPickedFromSettingsCallback = null
        binding.appDrawerOverlay.visibility = View.GONE
    }

    private fun loadInstalledApps() {
        appListStale = false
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
                            component = ComponentName(ri.activityInfo.packageName, ri.activityInfo.name)
                        )
                    }
                    .sortedBy { it.label.lowercase(Locale.getDefault()) }
            }
            appAdapter.submitList(apps)
        }
    }

    private fun showPinOptionsDialog(app: InstalledApp) {
        val options = arrayOf(
            "Mở trong khung 1",
            "Mở trong khung 2",
            "Mở trong khung 3",
            "Gán vào nút Bản đồ",
            "Gán vào nút Nhạc",
            "Gán vào nút Xe",
            "Mở ngoài khung, toàn màn hình"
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
                    6 -> {
                        closeAppDrawer()
                        launchPackageNormally(app.packageName)
                    }
                    5 -> {
                        prefs.carInfoPackage = app.packageName
                        Toast.makeText(this, "Đã gán ${app.label} vào nút Xe", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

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
        dlgBinding.seekSplitRatio.progress = (currentRatio - 25).coerceIn(0, 50)
        dlgBinding.tvSplitRatioValue.text = "${currentRatio}% / ${100 - currentRatio}%"
        dlgBinding.seekSplitRatio.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val r = 25 + progress
                dlgBinding.tvSplitRatioValue.text = "${r}% / ${100 - r}%"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        dlgBinding.swLockPipOrientation.isChecked = prefs.lockPipOrientation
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

        fun chosenMode(): PipLayoutMode = when (dlgBinding.rgPipLayout.checkedRadioButtonId) {
            R.id.rbMode2PipFull -> PipLayoutMode.TWO_PIP_FULL
            R.id.rbMode2PipWidget -> PipLayoutMode.TWO_PIP_WIDGET
            R.id.rbMode3PipStacked -> PipLayoutMode.THREE_PIP_STACKED
            R.id.rbMode3PipColumns -> PipLayoutMode.THREE_PIP_COLUMNS
            else -> PipLayoutMode.ONE_PIP_WIDGET
        }

        /** Chỉ hiện những dòng có dùng trong bố cục đang chọn. */
        fun refreshRows() {
            val mode = chosenMode()
            val used = prefs.pipSlotOrder.take(mode.visiblePipCount)
            dlgBinding.rowSlot1.visibility = if (1 in used) View.VISIBLE else View.GONE
            dlgBinding.rowSlot2.visibility = if (2 in used) View.VISIBLE else View.GONE
            dlgBinding.rowSlot3.visibility = if (3 in used) View.VISIBLE else View.GONE
            dlgBinding.rowColumn.visibility = if (mode.showWidgets) View.VISIBLE else View.GONE
        }
        dlgBinding.rgPipLayout.setOnCheckedChangeListener { _, _ -> refreshRows() }
        dlgBinding.tvColumnCards.text = Dashboard.summary(prefs, Dashboard.Zone.COLUMN)
        refreshRows()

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

        dlgBinding.btnResetPipOrder.setOnClickListener {
            prefs.pipSlotOrder = listOf(1, 2, 3)
            prefs.pipMainRatio = 55
            prefs.pipSubRatio = 50
            prefs.swapWidgetSide = false
            dlgBinding.seekSplitRatio.progress = 30 // 55%
            refreshRows()
            Toast.makeText(this, "Đã đặt lại vị trí và tỷ lệ", Toast.LENGTH_SHORT).show()
        }

        dlgBinding.btnClosePipSettings.setOnClickListener { dialog.dismiss() }

        fun applyChoice() {
            val selectedMode = chosenMode()
            prefs.pipLayoutMode = selectedMode
            prefs.pipMainRatio = 25 + dlgBinding.seekSplitRatio.progress
            prefs.lockPipOrientation = dlgBinding.swLockPipOrientation.isChecked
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
            runCatching { updateTpmsPower() }
        }

        dlgBinding.btnApplyPipSettings.setOnClickListener { applyChoice() }
        dlgBinding.btnColumnEdit.setOnClickListener {
            applyChoice()
            arrangeColumn()
        }

        dialog.show()
    }

    /** Mở app ngay trong khung: khung đang chạy app đó, rồi tới khung trống, rồi khung vừa dùng. */
    override fun openApp(pkg: String) {
        settingsPanel.close()
        if (pipHosts[slotOrder[0]]?.isSystemCapable != true) {
            launchPackageNormally(pkg) // bản Standard không nhúng được app
            return
        }
        val active = slotOrder.take(prefs.pipLayoutMode.visiblePipCount)
        val slot = active.firstOrNull { pipHosts[it]?.isRunning(pkg) == true }
            ?: active.firstOrNull { prefs.getPipPackage(it).isBlank() }
            ?: lastFocusedPipSlot.takeIf { it in active }
            ?: active.first()
        openInPip(slot, pkg)
    }

    private fun openInPip(slot: Int, pkg: String, delayMs: Long = 140L) {
        closeDashboard()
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

        if (host.isSystemCapable) {
            slotBinding.pipEmptyState.visibility = View.GONE
            slotBinding.pipSurface.visibility = View.VISIBLE
        }
        host.setOrientationLock(prefs.lockPipOrientation)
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
        timeText = timeFormat.format(now)
        val cal = Calendar.getInstance()
        val dayKey = cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
        if (dayKey != shownDayKey) { // ngày và âm lịch chỉ tính lại khi sang ngày
            shownDayKey = dayKey
            solarDate = dateFormat.format(now).replaceFirstChar { it.uppercaseChar() }
            val lunar = LunarCalendarUtil.solarToLunar(
                cal.get(Calendar.DAY_OF_MONTH), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.YEAR)
            )
            lunarDate = "${lunar.day}/${lunar.month}${if (lunar.isLeap) " nhuận" else ""} âm lịch"
        }
        statusStrip.setTime(timeText, solarDate, lunarDate)
        dashboard.onTime()
        column.onTime()
    }

    // ---------------------------------------------------------------- Màn phụ

    override fun arrangeDashboard() {
        settingsPanel.close()
        if (dashboard.isOpen) dashboard.setEditing(true) else openDashboard(edit = true)
    }

    override fun arrangeColumn() {
        settingsPanel.close()
        closeDashboard()
        if (!prefs.pipLayoutMode.showWidgets) {
            Toast.makeText(this, "Chọn bố cục có tiện ích trước", Toast.LENGTH_SHORT).show()
            showPipSettingsDialog()
            return
        }
        exitPaneFullscreen()
        binding.workspaceContainer.post { column.setEditing(true) }
    }

    private fun openDashboard(edit: Boolean = false) {
        val w = binding.workspaceContainer.width
        val h = binding.workspaceContainer.height
        if (w <= 0 || h <= 0) return
        pipHosts.values.forEach { it.setHidden(true) }
        binding.workspaceContainer.visibility = View.INVISIBLE
        dashboard.open(w, h, edit)
    }

    private fun closeDashboard() {
        if (!dashboard.isOpen) return
        dashboard.close()
        binding.workspaceContainer.visibility = View.VISIBLE
        pipHosts.values.forEach { it.setHidden(false) }
        redrawGlass()
    }

    private fun reopenDashboard() {
        val editing = dashboard.isEditing
        dashboard.close()
        dashboard.open(binding.workspaceContainer.width, binding.workspaceContainer.height, editing)
    }

    /** Chỉ mở cổng USB khi có chỗ hiện áp suất lốp. */
    private fun updateTpmsPower() {
        val card = Dashboard.Card.TPMS
        val needed = Dashboard.has(prefs, Dashboard.Zone.SCREEN, card) ||
            (prefs.pipLayoutMode.showWidgets && Dashboard.has(prefs, Dashboard.Zone.COLUMN, card))
        if (needed) tpms.start() else tpms.stop()
    }

    override fun onDashboardChanged() {
        updateTpmsPower()
        column.refresh()
        if (dashboard.isOpen) reopenDashboard()
    }

    override fun tpmsReport(): String {
        val bytes = tpms.lastBytes.ifBlank { "chưa có" }
        return "Đầu thu áp suất lốp: ${tpms.status.ifBlank { "đang nhận dữ liệu" }}\nDữ liệu thô (chạm để làm mới): $bytes"
    }

    override fun mediaPrevious() = mediaBridge.previous()

    override fun mediaPlayPause() = mediaBridge.togglePlayPause()

    override fun mediaNext() = mediaBridge.next()

    override fun currentMedia(): MediaInfo? = mediaBridge.current

    override fun clockText(): String = timeText

    override fun solarText(): String = solarDate

    override fun lunarText(): String = lunarDate

    override fun speed(): Int = gpsTracker.currentSpeedKmh

    override fun hasGpsFix(): Boolean = gpsFix

    override fun openCalendar(anchor: View) = calendarPopup.open(anchor)

    override fun hasNotificationAccess(): Boolean = mediaBridge.hasNotificationAccess()

    override fun loadWeather(onReady: (WeatherNow?) -> Unit) {
        lifecycleScope.launch { onReady(weather.load()) }
    }

    override fun chooseWeatherPlace() {
        val input = EditText(this)
        input.hint = "Tên thành phố"
        input.setSingleLine()
        val box = FrameLayout(this)
        val pad = dpToPx(24)
        box.setPadding(pad, dpToPx(8), pad, 0)
        box.addView(input)
        AlertDialog.Builder(this)
            .setTitle("Nơi xem thời tiết")
            .setView(box)
            .setPositiveButton("Tìm") { _, _ -> searchWeatherPlace(input.text.toString().trim()) }
            .setNeutralButton("Theo vị trí xe") { _, _ -> applyWeatherPlace(null) }
            .setNegativeButton("Huỷ", null)
            .show()
    }

    private fun searchWeatherPlace(query: String) {
        if (query.length < 2) return
        lifecycleScope.launch {
            val found = weather.search(query)
            if (found.isEmpty()) {
                Toast.makeText(this@MainActivity, "Không tìm thấy, thử tên khác hoặc kiểm tra mạng", Toast.LENGTH_SHORT).show()
            } else {
                AlertDialog.Builder(this@MainActivity)
                    .setItems(found.map { it.name }.toTypedArray()) { _, i -> applyWeatherPlace(found[i]) }
                    .show()
            }
        }
    }

    private fun applyWeatherPlace(place: WeatherPlace?) {
        weather.choose(place)
        dashboard.refreshWeather()
        column.refreshWeather()
        settingsPanel.refresh()
    }

    // Widget Android của các ứng dụng khác

    override fun onDashboardLayoutChanged() {
        runCatching { updateTpmsPower() }
    }

    override fun widgetProviders(): List<Pair<AppWidgetProviderInfo, String>> =
        runCatching { AppWidgetManager.getInstance(this).installedProviders }.getOrDefault(emptyList())
            .map { it to getAppLabelOrPackage(it.provider.packageName) }
            .sortedBy { it.second.lowercase(Locale.getDefault()) }

    override fun addWidget(info: AppWidgetProviderInfo, target: Dashboard) {
        pendingBoard = target
        bindWidget(info.provider)
    }

    override fun pickCardImage(target: Dashboard) {
        pendingBoard = target
        pickImage(REQ_CARD_IMAGE)
    }

    override fun pickAppFor(onPicked: (String) -> Unit) = showAppDrawer(pickSlot = null, onPicked = onPicked)

    override fun openWallpaperSettings() = settingsPanel.openAppearance()

    @Suppress("DEPRECATION")
    private fun bindWidget(provider: ComponentName) {
        val id = widgetHost.allocateAppWidgetId()
        pendingWidget = id
        val bound = runCatching { AppWidgetManager.getInstance(this).bindAppWidgetIdIfAllowed(id, provider) }
            .getOrDefault(false)
        if (bound) {
            setUpWidget(id)
            return
        }
        val ask = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, provider)
        if (runCatching { startActivityForResult(ask, REQ_WIDGET_BIND) }.isFailure) {
            dropPendingWidget()
            Toast.makeText(this, "Máy này không cho thêm widget", Toast.LENGTH_SHORT).show()
        }
    }

    private fun setUpWidget(id: Int) {
        val info = AppWidgetManager.getInstance(this).getAppWidgetInfo(id)
        if (info?.configure == null) {
            saveWidget(id)
            return
        }
        val started = runCatching {
            widgetHost.startAppWidgetConfigureActivityForResult(this, id, 0, REQ_WIDGET_SETUP, null)
        }.isSuccess
        if (!started) saveWidget(id)
    }

    private fun saveWidget(id: Int) {
        pendingWidget = 0
        runCatching { widgetHost.startListening() }
        (pendingBoard ?: dashboard).addWidgetId(id)
    }

    private fun dropPendingWidget() {
        runCatching { widgetHost.deleteAppWidgetId(pendingWidget) }
        pendingWidget = 0
    }

    override fun deleteWidget(id: Int) {
        runCatching { widgetHost.deleteAppWidgetId(id) }
    }

    override fun widgetView(id: Int, widthDp: Int, heightDp: Int): View? = runCatching {
        val info = AppWidgetManager.getInstance(this).getAppWidgetInfo(id) ?: return null
        val view = widgetHost.createView(this, id, info)
        // Báo cỡ thật để widget tự chọn bố cục vừa ô
        @Suppress("DEPRECATION")
        view.updateAppWidgetSize(null, widthDp, heightDp, widthDp, heightDp)
        view
    }.getOrNull()

    /** null: bản Standard không có quyền đổi mục này. */
    override fun isForceResizeOn(): Boolean? {
        if (Process.myUid() != Process.SYSTEM_UID) return null
        return Settings.Global.getInt(contentResolver, FORCE_RESIZABLE, 0) == 1
    }

    override fun setForceResize(on: Boolean) {
        runCatching { Settings.Global.putInt(contentResolver, FORCE_RESIZABLE, if (on) 1 else 0) }
        if (on) prefs.forceResizeBoot = bootCount()
    }

    private fun bootCount(): Int = Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, 0)

    /** Đã bật và máy đã khởi động lại từ lúc bật. */
    private fun isForceResizeActive(): Boolean =
        isForceResizeOn() == true && prefs.forceResizeBoot != bootCount()

    /** Hỏi một lần mỗi lượt mở launcher, kể cả khi nhiều khung cùng cần. */
    private fun askForceResize() {
        if (askedForceResize || isFinishing) return
        askedForceResize = true
        AlertDialog.Builder(this)
            .setTitle("Cho mọi ứng dụng chạy trong khung?")
            .setMessage(
                "Trên Android 9, ứng dụng này chỉ chạy trong khung khi bật chế độ ép co giãn. " +
                    "Máy cần khởi động lại một lần."
            )
            .setPositiveButton("Bật và khởi động lại") { _, _ ->
                setForceResize(true)
                if (gpsTracker.currentSpeedKmh > 0) {
                    Toast.makeText(this, "Đã bật. Dừng xe rồi khởi động lại máy", Toast.LENGTH_LONG).show()
                } else {
                    val power = getSystemService(Context.POWER_SERVICE) as PowerManager
                    runCatching { power.reboot(null) }.onFailure {
                        Toast.makeText(this, "Đã bật. Hãy tự khởi động lại máy", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("Để sau", null)
            .show()
    }

    // ---------------------------------------------------------------- SettingsPanel.Actions

    override fun onAppearanceChanged() {
        applyAppearance()
        updateClockAndCalendar()
        column.refresh()
        if (dashboard.isOpen) reopenDashboard()
    }

    override fun onThemeChanged() {
        appInstance.applyTheme()
        clockHandler.post { recreate() } // màu chữ và icon đổi theo tài nguyên nên cần dựng lại màn hình
    }

    override fun loadWallpaperThumb(id: String, onReady: (Bitmap) -> Unit) {
        lifecycleScope.launch {
            val bmp = withContext(Dispatchers.Default) {
                runCatching { Wallpapers.thumbnail(applicationContext, id) }.getOrNull()
            }
            if (bmp != null) onReady(bmp)
        }
    }

    override fun pickWallpaperImage() = pickImage(REQ_WALLPAPER)

    @Suppress("DEPRECATION")
    private fun pickImage(request: Int) {
        // Nhiều ROM màn ô tô không có trình chọn tệp chuẩn nên thử lần lượt hai cách
        for (action in listOf(Intent.ACTION_OPEN_DOCUMENT, Intent.ACTION_GET_CONTENT)) {
            val intent = Intent(action).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
            if (runCatching { startActivityForResult(intent, request) }.isSuccess) return
        }
        Toast.makeText(this, "Máy này chưa có ứng dụng chọn ảnh", Toast.LENGTH_SHORT).show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode == REQ_WIDGET_BIND || requestCode == REQ_WIDGET_SETUP) {
            val id = pendingWidget
            when {
                id == 0 -> Unit
                resultCode != RESULT_OK -> dropPendingWidget()
                requestCode == REQ_WIDGET_BIND -> setUpWidget(id)
                else -> saveWidget(id)
            }
            return
        }
        if (resultCode != RESULT_OK || uri == null) return
        if (requestCode == REQ_CARD_IMAGE) {
            lifecycleScope.launch {
                val name = withContext(Dispatchers.IO) { CardImages.importImage(applicationContext, uri) }
                if (name != null) (pendingBoard ?: dashboard).addImage(name)
                else Toast.makeText(this@MainActivity, "Không đọc được ảnh này", Toast.LENGTH_SHORT).show()
            }
            return
        }
        if (requestCode != REQ_WALLPAPER) return
        val dm = resources.displayMetrics
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                Wallpapers.importCustom(applicationContext, uri, dm.widthPixels, dm.heightPixels)
            }
            if (saved) {
                prefs.wallpaperId = Wallpapers.CUSTOM
                wallpaperKey = "" // cùng tên nhưng nội dung ảnh đã khác
                applyWallpaper()
                settingsPanel.refresh()
            } else {
                Toast.makeText(this@MainActivity, "Không đọc được ảnh này", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onPerformanceChanged() {
        perf = PerfProfile.resolve(this, prefs)
        iconLoader.resize(perf.iconCacheKb)
        pipHosts.values.forEach { it.setRenderScale(perf.renderScale) }
        gpsTracker.start(perf.gpsIntervalMs)
        applyAppearance()
    }

    override fun onPipPrefsChanged() {
        pipHosts.values.forEach {
            it.setOrientationLock(prefs.lockPipOrientation)
            it.pauseWhenHidden = prefs.suspendWhenHidden
            it.autoFit = prefs.autoFitDpi
        }
    }

    override fun openPipLayout() {
        settingsPanel.close()
        closeDashboard()
        showPipSettingsDialog()
    }

    override fun pickDockApp(target: SettingsPanel.DockTarget) {
        showAppDrawer(pickSlot = null) { pkg ->
            when (target) {
                SettingsPanel.DockTarget.MAP -> prefs.mapPackage = pkg
                SettingsPanel.DockTarget.MUSIC -> prefs.musicPackage = pkg
                SettingsPanel.DockTarget.CAR -> prefs.carInfoPackage = pkg
            }
            settingsPanel.open()
        }
        binding.tvDrawerTitle.text = "Chọn ứng dụng cho ${target.label}"
    }

    override fun dockAppLabel(target: SettingsPanel.DockTarget): String {
        val pkg = when (target) {
            SettingsPanel.DockTarget.MAP -> prefs.mapPackage
            SettingsPanel.DockTarget.MUSIC -> prefs.musicPackage
            SettingsPanel.DockTarget.CAR -> prefs.carInfoPackage
        }
        return if (pkg.isBlank()) "Chưa chọn" else getAppLabelOrPackage(pkg)
    }

    override fun performanceReport(): String {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        val mb = 1024L * 1024L
        val rt = Runtime.getRuntime()
        val heap = (rt.totalMemory() - rt.freeMemory() + android.os.Debug.getNativeHeapAllocatedSize()) / mb
        return "Đang dùng: ${perf.mode.label}, độ nét khung ${(perf.renderScale * 100).roundToInt()}%\n" +
            "RAM máy còn trống: ${info.availMem / mb} / ${info.totalMem / mb} MB\n" +
            "Launcher đang giữ: khoảng $heap MB (chưa tính đồ hoạ)"
    }

    override fun freeMemory() {
        iconLoader.clear()
        binding.rvApps.recycledViewPool.clear()
    }

    override fun systemReport(): String = SystemProbe.formatReport(SystemProbe.inspect(this))

    override fun checkOta(onStatus: (String) -> Unit) {
        onStatus("Đang kiểm tra bản cập nhật...")
        lifecycleScope.launch {
            when (val res = otaManager.checkForUpdate(prefs.otaChannel)) {
                is OtaCheckResult.UpToDate -> onStatus("Bạn đang dùng bản mới nhất (v${res.currentVersion}).")
                is OtaCheckResult.Error -> onStatus(res.message)
                is OtaCheckResult.UpdateAvailable -> {
                    val rel = res.release
                    onStatus("Có bản mới v${rel.versionName}, đang tải...")
                    var shownPercent = -1
                    otaManager.downloadAndVerify(rel) { pct ->
                        if (pct != shownPercent) {
                            shownPercent = pct
                            runOnUiThread { onStatus("Đang tải v${rel.versionName}: $pct%") }
                        }
                    }.onSuccess { apk ->
                        if (gpsTracker.currentSpeedKmh > 0) {
                            onStatus("Đã tải xong v${rel.versionName}. Dừng xe hẳn rồi bấm Kiểm tra lại để cài.")
                        } else {
                            onStatus("Đã tải xong, đang cài đặt...")
                            otaManager.installApk(apk)
                        }
                    }.onFailure { onStatus("Lỗi tải bản cập nhật: ${it.message}") }
                }
            }
        }
    }

    override fun openDefaultLauncherSettings() = openSystemScreen(Settings.ACTION_HOME_SETTINGS)

    override fun openNotificationAccess() = openSystemScreen(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)

    override fun openAndroidSettings() = openSystemScreen(Settings.ACTION_SETTINGS)

    private fun openSystemScreen(action: String) {
        runCatching { startActivity(Intent(action)) }.onFailure {
            Toast.makeText(this, "Máy này không có màn cài đặt đó", Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        private const val REQ_LOCATION = 1001
        private const val REQ_WALLPAPER = 1002
        private const val REQ_WIDGET_BIND = 1003
        private const val REQ_CARD_IMAGE = 1005
        private const val REQ_WIDGET_SETUP = 1004
        private const val WIDGET_HOST_ID = 1024
        private const val FORCE_RESIZABLE = "force_resizable_activities"
    }
}
