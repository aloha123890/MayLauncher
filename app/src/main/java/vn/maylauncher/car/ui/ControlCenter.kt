package vn.maylauncher.car.ui

import android.annotation.SuppressLint
import android.app.Notification
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.StatusBarNotification
import android.telephony.TelephonyManager
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import vn.maylauncher.car.R
import vn.maylauncher.car.media.MayNotificationListenerService
import vn.maylauncher.car.ui.glass.Glass
import vn.maylauncher.car.ui.glass.GlassStyle
import kotlin.math.roundToInt

/**
 * Bảng điều khiển nhanh. Bản System bật/tắt trực tiếp; bản Standard mở đúng màn cài đặt của Android.
 * Chỉ dựng và lắng nghe hệ thống trong lúc đang mở.
 */
class ControlCenter(
    private val container: FrameLayout,
    private val hasNotificationAccess: () -> Boolean,
    private val openNotificationAccess: () -> Unit
) {
    private enum class Page { NOTIFICATIONS, WIFI, BLUETOOTH, DATA, HOTSPOT, SOUND }

    private class Tile(val root: View, val badge: ImageView, val state: TextView)

    private val ctx = container.context
    private val app = ctx.applicationContext
    private val density = ctx.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private val isSystem = Process.myUid() == Process.SYSTEM_UID

    private val wifi = app.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val bluetooth: BluetoothAdapter? =
        (app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    private val telephony = app.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
    private val connectivity = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val wifiPicker = WifiPicker(app, wifi)
    private val btPicker = BluetoothPicker(app, bluetooth)
    private var page = Page.NOTIFICATIONS
    private var scanStartedAt = 0L

    private var panel: View? = null
    private var wifiTile: Tile? = null
    private var btTile: Tile? = null
    private var dataTile: Tile? = null
    private var hotspotTile: Tile? = null
    private var volume: GlassSlider? = null
    private var brightness: GlassSlider? = null
    private var autoBrightness: TextView? = null
    private var notifications: LinearLayout? = null

    private val refreshRunnable = Runnable { refresh() }
    private val notificationsRunnable = Runnable { if (page == Page.NOTIFICATIONS) renderPage() }
    private val notificationListener: () -> Unit = {
        handler.removeCallbacks(notificationsRunnable)
        handler.postDelayed(notificationsRunnable, 120L)
    }
    private val pageRunnable = Runnable { renderPage() }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothDevice.ACTION_FOUND -> btPicker.onFound(intent)
                WifiManager.SUPPLICANT_STATE_CHANGED_ACTION -> {
                    val error = intent.getIntExtra(WifiManager.EXTRA_SUPPLICANT_ERROR, 0)
                    if (error == WifiManager.ERROR_AUTHENTICATING && wifiPicker.dropPending()) toast("Sai mật khẩu Wi-Fi")
                }
            }
            refreshSoon(0L)
            if (page == Page.WIFI || page == Page.BLUETOOTH) renderSoon(200L)
        }
    }

    val isOpen: Boolean get() = panel != null

    fun toggle() = if (isOpen) close() else open()

    fun open() {
        if (isOpen) return
        val view = build()
        panel = view
        container.removeAllViews()
        val dm = ctx.resources.displayMetrics
        val width = minOf((dm.widthPixels * 0.9f).toInt(), dp(1080))
        container.addView(view, FrameLayout.LayoutParams(width, WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        container.setOnClickListener { close() }
        container.visibility = View.VISIBLE

        app.registerReceiver(receiver, IntentFilter().apply {
            addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
            addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction("android.net.wifi.WIFI_AP_STATE_CHANGED")
            addAction(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
            addAction(WifiManager.SUPPLICANT_STATE_CHANGED_ACTION)
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction("android.media.VOLUME_CHANGED_ACTION")
        })
        MayNotificationListenerService.listeners.add(notificationListener)
        refresh()
        page = Page.NOTIFICATIONS
        renderPage()

        view.translationY = -dp(60).toFloat()
        view.alpha = 0f
        view.animate().translationY(0f).alpha(1f).setDuration(180L).withLayer().start()
    }

    /** Mở thẳng danh sách Wi-Fi. */
    fun openWifi() {
        open()
        showPage(Page.WIFI)
    }

    fun close() {
        val view = panel ?: return
        panel = null
        runCatching { app.unregisterReceiver(receiver) }
        btPicker.stop()
        MayNotificationListenerService.listeners.remove(notificationListener)
        handler.removeCallbacksAndMessages(null)
        view.animate().translationY(-dp(60).toFloat()).alpha(0f).setDuration(130L).withLayer().withEndAction {
            if (panel == null) {
                container.visibility = View.GONE
                container.removeAllViews()
            }
        }.start()
    }

    // ---------------------------------------------------------------- Dựng giao diện

    private fun build(): View {
        val root = LinearLayout(ctx)
        root.background = Glass.surface(root, GlassStyle.PANEL, 32f)
        root.setPadding(dp(20), dp(20), dp(20), dp(20))
        root.isClickable = true

        val left = column()
        val row1 = LinearLayout(ctx)
        val row2 = LinearLayout(ctx)
        wifiTile = tile(row1, R.drawable.ic_wifi, "Wi-Fi", false, Page.WIFI) { toggleWifi() }
        btTile = tile(row1, R.drawable.ic_bluetooth, "Bluetooth", true, Page.BLUETOOTH) { toggleBluetooth() }
        dataTile = tile(row2, R.drawable.ic_signal, "Dữ liệu", false, Page.DATA) { toggleData() }
        hotspotTile = tile(row2, R.drawable.ic_hotspot, "Điểm phát", true, Page.HOTSPOT) { showPage(Page.HOTSPOT) }
        left.addView(row1, LinearLayout.LayoutParams(MATCH, dp(84)))
        left.addView(row2, LinearLayout.LayoutParams(MATCH, dp(84)).apply { topMargin = dp(12) })

        val vol = GlassSlider(ctx) { setVolume(it) }
        volume = vol
        left.addView(sliderRow(R.drawable.ic_volume, vol, null, Page.SOUND), rowParams())

        val auto = label("A", 17f, R.color.text_primary, true).apply {
            gravity = Gravity.CENTER
            contentDescription = "Độ sáng tự động"
            setOnClickListener { toggleAutoBrightness() }
        }
        autoBrightness = auto
        val bright = GlassSlider(ctx) { setBrightness(it) }
        brightness = bright
        left.addView(sliderRow(R.drawable.ic_brightness, bright, auto, null), rowParams())
        root.addView(left, LinearLayout.LayoutParams(0, WRAP, 1f))

        val list = column()
        notifications = list
        val scroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            addView(list)
        }
        val right = FrameLayout(ctx).apply {
            background = Glass.plain(ctx, GlassStyle.BUTTON, 24f)
            clipToOutline = true
            addView(scroll, FrameLayout.LayoutParams(MATCH, MATCH))
        }
        root.addView(right, LinearLayout.LayoutParams(0, dp(84 * 2 + 12 + (76 + 12) * 2), 0.9f).apply {
            marginStart = dp(16)
        })
        return root
    }

    private fun tile(
        row: LinearLayout, icon: Int, title: String, last: Boolean, target: Page, onClick: () -> Unit
    ): Tile {
        val badge = ImageView(ctx).apply {
            setImageResource(icon)
            setPadding(dp(11), dp(11), dp(11), dp(11))
        }
        val state = label("", 13f, R.color.text_secondary, false).apply { maxLines = 1 }
        val texts = column()
        texts.addView(label(title, 16f, R.color.text_primary, true).apply { maxLines = 1 })
        texts.addView(state)
        val root = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(10), 0)
            addView(badge, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = dp(12) })
            setOnClickListener { onClick() }
            setOnLongClickListener {
                showPage(target)
                true
            }
        }
        row.addView(root, LinearLayout.LayoutParams(0, MATCH, 1f).apply { if (!last) marginEnd = dp(12) })
        return Tile(root, badge, state)
    }

    private fun sliderRow(icon: Int, slider: GlassSlider, trailing: View?, target: Page?): View =
        LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = Glass.plain(ctx, GlassStyle.BUTTON, 24f)
            setPadding(dp(10), 0, dp(18), 0)
            val image = ImageView(ctx).apply {
                setImageResource(icon)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                val open = { if (target != null) showPage(target) else openScreen(Settings.ACTION_DISPLAY_SETTINGS) }
                if (target != null) setOnClickListener { open() }
                setOnLongClickListener {
                    open()
                    true
                }
            }
            addView(image, LinearLayout.LayoutParams(dp(46), dp(46)))
            addView(slider, LinearLayout.LayoutParams(0, MATCH, 1f).apply { marginStart = dp(8) })
            if (trailing != null) {
                addView(trailing, LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginStart = dp(14) })
            }
        }

    private fun paint(tile: Tile?, on: Boolean, state: String) {
        if (tile == null) return
        tile.state.text = state
        tile.root.background = rounded(if (on) R.color.tile_on else R.color.tile_off, 24)
        tile.badge.background = rounded(if (on) R.color.accent_cyan else R.color.track, 24)
        tile.badge.imageTintList =
            ColorStateList.valueOf(if (on) Color.WHITE else ContextCompat.getColor(ctx, R.color.icon))
    }

    // ---------------------------------------------------------------- Các trang bên phải

    private fun showPage(target: Page) {
        if (page == Page.BLUETOOTH) btPicker.stop()
        page = target
        scanStartedAt = SystemClock.uptimeMillis()
        when (target) {
            Page.WIFI -> wifiPicker.scan()
            Page.BLUETOOTH -> btPicker.start()
            else -> Unit
        }
        renderPage()
        if (target == Page.WIFI) renderSoon(6500L)
    }

    private fun renderSoon(delayMs: Long) {
        handler.removeCallbacks(pageRunnable)
        handler.postDelayed(pageRunnable, delayMs)
    }

    private fun renderPage() {
        val list = notifications ?: return
        if (!isOpen) return
        list.removeAllViews()
        list.setPadding(dp(14), dp(14), dp(14), dp(14))
        when (page) {
            Page.NOTIFICATIONS -> showNotifications(list)
            Page.WIFI -> {
                header(list, "Mạng Wi-Fi", Settings.ACTION_WIFI_SETTINGS)
                showWifi(list)
            }
            Page.BLUETOOTH -> {
                header(list, "Bluetooth", Settings.ACTION_BLUETOOTH_SETTINGS)
                showBluetooth(list)
            }
            Page.DATA -> {
                header(list, "Dữ liệu di động", Settings.ACTION_DATA_ROAMING_SETTINGS)
                val on = isDataOn()
                option(list, if (on) "Tắt dữ liệu di động" else "Bật dữ liệu di động", null, on) { toggleData() }
                option(list, "Mạng và chuyển vùng", null, false) { openScreen(Settings.ACTION_DATA_ROAMING_SETTINGS) }
                option(list, "Dung lượng đã dùng", null, false) { openScreen(ACTION_DATA_USAGE) }
            }
            Page.HOTSPOT -> {
                header(list, "Điểm phát Wi-Fi", ACTION_TETHER)
                val info = if (isSystem) wifiPicker.hotspotInfo() else null
                if (info != null && info.first.isNotBlank()) {
                    option(list, info.first, if (info.second.isBlank()) "Không mật khẩu" else "Mật khẩu: ${info.second}", false) {
                        openScreen(ACTION_TETHER)
                    }
                }
                option(list, "Bật, tắt và đổi tên", null, false) { openScreen(ACTION_TETHER) }
            }
            Page.SOUND -> {
                header(list, "Âm lượng", Settings.ACTION_SOUND_SETTINGS)
                stream(list, "Nhạc và video", AudioManager.STREAM_MUSIC)
                stream(list, "Cuộc gọi", AudioManager.STREAM_VOICE_CALL)
                stream(list, "Chuông", AudioManager.STREAM_RING)
                stream(list, "Báo thức", AudioManager.STREAM_ALARM)
            }
        }
    }

    private fun header(list: LinearLayout, title: String, settingsAction: String) {
        val row = LinearLayout(ctx)
        row.gravity = Gravity.CENTER_VERTICAL
        row.addView(iconButton(R.drawable.ic_back, "Quay lại") { showPage(Page.NOTIFICATIONS) }, LinearLayout.LayoutParams(dp(46), dp(42)))
        row.addView(
            label(title, 17f, R.color.text_primary, true),
            LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = dp(12) }
        )
        row.addView(iconButton(R.drawable.ic_settings, "Cài đặt") { openScreen(settingsAction) }, LinearLayout.LayoutParams(dp(46), dp(42)))
        list.addView(row, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) })
    }

    private fun iconButton(icon: Int, name: String, onClick: () -> Unit) = ImageView(ctx).apply {
        setImageResource(icon)
        setPadding(dp(11), dp(9), dp(11), dp(9))
        background = Glass.button(ctx, radiusDp = 14f)
        contentDescription = name
        setOnClickListener { onClick() }
    }

    private fun option(
        list: LinearLayout, title: String, hint: String?, active: Boolean,
        icon: Int = 0, iconAlpha: Float = 1f, onLong: (() -> Unit)? = null, onClick: () -> Unit
    ) {
        val texts = column()
        texts.addView(label(title, 15f, R.color.text_primary, true).apply { maxLines = 1 })
        if (hint != null) texts.addView(label(hint, 13f, if (active) R.color.accent_cyan else R.color.text_secondary, false))
        val row = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(58)
            background = rounded(if (active) R.color.tile_on else R.color.tile_off, 18)
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        if (icon != 0) {
            val image = ImageView(ctx)
            image.setImageResource(icon)
            image.alpha = iconAlpha
            row.addView(image, LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(14) })
        }
        row.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
        row.setOnClickListener { onClick() }
        if (onLong != null) {
            row.setOnLongClickListener {
                onLong()
                true
            }
        }
        list.addView(row, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(8) })
    }

    private fun stream(list: LinearLayout, title: String, stream: Int) {
        val max = audio.getStreamMaxVolume(stream).coerceAtLeast(1)
        list.addView(label(title, 14f, R.color.text_secondary, true))
        val slider = GlassSlider(ctx) { value ->
            runCatching { audio.setStreamVolume(stream, (value * max).roundToInt(), 0) }
        }
        slider.value = audio.getStreamVolume(stream) / max.toFloat()
        list.addView(slider, LinearLayout.LayoutParams(MATCH, dp(50)).apply { bottomMargin = dp(8) })
    }

    // Wi-Fi

    private fun showWifi(list: LinearLayout) {
        if (runCatching { wifi?.isWifiEnabled == true }.getOrDefault(false).not()) {
            option(list, "Wi-Fi đang tắt", "Chạm để bật", false, R.drawable.ic_wifi, 0.4f) {
                toggleWifi()
                handler.postDelayed({ if (page == Page.WIFI) wifiPicker.scan() }, 2500L)
            }
            return
        }
        val networks = wifiPicker.networks()
        if (networks.isEmpty()) {
            val waiting = SystemClock.uptimeMillis() - scanStartedAt < 6000L
            when {
                waiting -> list.addView(message("Đang tìm mạng..."))
                !wifiPicker.isLocationOn() ->
                    option(list, "Cần bật Vị trí để tìm mạng", "Chạm để mở", false) {
                        openScreen(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                    }
                else -> option(list, "Không thấy mạng nào", "Chạm để tìm lại", false) { showPage(Page.WIFI) }
            }
            return
        }
        for (n in networks.take(25)) {
            val hint = when {
                n.connected -> "Đã kết nối"
                n.saved -> "Đã lưu"
                n.secured -> "Có mật khẩu"
                else -> "Không mật khẩu"
            }
            option(
                list, n.ssid, hint, n.connected, R.drawable.ic_wifi, 0.35f + 0.65f * n.level / 3f,
                onLong = if (n.saved && isSystem) ({ confirmForget(n.ssid) }) else null
            ) { chooseNetwork(n) }
        }
    }

    private fun chooseNetwork(n: WifiPicker.Network) {
        when {
            n.connected -> Unit
            !wifiPicker.canConnect -> openScreen(Settings.ACTION_WIFI_SETTINGS)
            n.saved -> connecting(wifiPicker.connectSaved(n.ssid), n.ssid)
            !n.simple -> openScreen(Settings.ACTION_WIFI_SETTINGS) // WEP, WPA3 riêng, mạng doanh nghiệp
            !n.secured -> connecting(wifiPicker.connectNew(n.ssid, null), n.ssid)
            else -> askPassword(n.ssid)
        }
    }

    private fun connecting(ok: Boolean, ssid: String) {
        if (ok) {
            toast("Đang kết nối $ssid")
            renderSoon(3500L)
        } else {
            openScreen(Settings.ACTION_WIFI_SETTINGS)
        }
    }

    private fun askPassword(ssid: String) {
        val input = EditText(ctx).apply {
            hint = "Mật khẩu"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setSingleLine()
            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
        }
        val box = FrameLayout(ctx).apply {
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(ctx)
            .setTitle(ssid)
            .setView(box)
            .setNegativeButton("Huỷ", null)
            .setPositiveButton("Kết nối") { _, _ ->
                val password = input.text.toString()
                if (password.length in 8..63) {
                    connecting(wifiPicker.connectNew(ssid, password), ssid)
                } else {
                    toast("Mật khẩu Wi-Fi có từ 8 đến 63 ký tự")
                }
            }
            .create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        input.requestFocus()
    }

    private fun confirmForget(ssid: String) {
        AlertDialog.Builder(ctx)
            .setTitle("Quên mạng $ssid?")
            .setNegativeButton("Huỷ", null)
            .setPositiveButton("Quên") { _, _ ->
                wifiPicker.forget(ssid)
                renderSoon(500L)
            }
            .show()
    }

    // Bluetooth

    private fun showBluetooth(list: LinearLayout) {
        if (bluetooth == null) {
            list.addView(message("Máy không có Bluetooth"))
            return
        }
        if (runCatching { bluetooth?.isEnabled == true }.getOrDefault(false).not()) {
            option(list, "Bluetooth đang tắt", "Chạm để bật", false, R.drawable.ic_bluetooth, 0.4f) {
                toggleBluetooth()
                handler.postDelayed({ if (page == Page.BLUETOOTH) btPicker.start() }, 2500L)
            }
            return
        }
        for (device in btPicker.paired()) {
            val on = btPicker.isConnected(device)
            option(
                list, btPicker.name(device) ?: device.address, if (on) "Đã kết nối" else "Đã ghép đôi", on,
                R.drawable.ic_bluetooth
            ) {
                if (!on) {
                    toast("Đang kết nối...")
                    btPicker.connect(device)
                    renderSoon(4000L)
                }
            }
        }
        list.addView(label("Thiết bị ở gần", 13f, R.color.text_secondary, true).apply { setPadding(dp(4), dp(8), 0, dp(8)) })
        val nearby = btPicker.nearby()
        if (nearby.isEmpty()) {
            option(list, "Tìm lại", "Bật Bluetooth trên thiết bị kia và mở màn ghép đôi", false) { showPage(Page.BLUETOOTH) }
        }
        for (device in nearby) {
            option(list, btPicker.name(device).orEmpty(), "Chạm để ghép đôi", false, R.drawable.ic_bluetooth) {
                if (btPicker.pair(device)) toast("Đang ghép đôi...") else openScreen(Settings.ACTION_BLUETOOTH_SETTINGS)
            }
        }
    }

    private fun toast(value: String) = Toast.makeText(ctx, value, Toast.LENGTH_SHORT).show()

    // Thông báo

    private fun showNotifications(list: LinearLayout) {
        if (!hasNotificationAccess()) {
            list.addView(message("Chưa có quyền đọc thông báo"))
            list.addView(label("Cấp quyền", 15f, R.color.on_accent, true).apply {
                gravity = Gravity.CENTER
                background = Glass.button(ctx, active = true, radiusDp = 23f)
                setOnClickListener {
                    close()
                    openNotificationAccess()
                }
            }, LinearLayout.LayoutParams(dp(150), dp(46)).apply { gravity = Gravity.CENTER_HORIZONTAL })
            return
        }
        val items = MayNotificationListenerService.current(12)
        if (items.isEmpty()) {
            list.addView(message("Không có thông báo"))
            return
        }
        items.forEach { list.addView(notificationRow(it), LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(8) }) }
        list.addView(label("Xoá hết", 14f, R.color.accent_cyan, true).apply {
            gravity = Gravity.CENTER
            setOnClickListener { MayNotificationListenerService.dismissAll() }
        }, LinearLayout.LayoutParams(MATCH, dp(44)))
    }

    private fun notificationRow(sbn: StatusBarNotification): View {
        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val body = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val texts = column()
        texts.addView(label(title.ifBlank { sbn.packageName }, 15f, R.color.text_primary, true).apply { maxLines = 1 })
        if (body.isNotBlank()) texts.addView(label(body, 13f, R.color.text_secondary, false).apply { maxLines = 2 })
        val icon = ImageView(ctx)
        runCatching { icon.setImageDrawable(ctx.packageManager.getApplicationIcon(sbn.packageName)) }
        return LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(R.color.tile_off, 18)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            addView(icon, LinearLayout.LayoutParams(dp(38), dp(38)))
            addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = dp(12) })
            setOnClickListener {
                close()
                runCatching { sbn.notification.contentIntent?.send() }
            }
            setOnLongClickListener {
                MayNotificationListenerService.dismiss(sbn.key)
                true
            }
        }
    }

    // ---------------------------------------------------------------- Trạng thái

    private fun refreshSoon(delayMs: Long) {
        handler.removeCallbacks(refreshRunnable)
        handler.postDelayed(refreshRunnable, delayMs)
    }

    private fun refresh() {
        if (!isOpen) return
        val wifiOn = runCatching { wifi?.isWifiEnabled == true }.getOrDefault(false)
        paint(wifiTile, wifiOn, if (wifiOn) wifiName() else "Tắt")

        val btOn = runCatching { bluetooth?.isEnabled == true }.getOrDefault(false)
        paint(btTile, btOn, if (bluetooth == null) "Không có" else if (btOn) "Bật" else "Tắt")

        val dataOn = isDataOn()
        val operator = runCatching { telephony?.networkOperatorName }.getOrNull().orEmpty()
        paint(dataTile, dataOn, if (dataOn) operator.ifBlank { "Bật" } else "Tắt")

        val hotspotOn = runCatching {
            WifiManager::class.java.getMethod("isWifiApEnabled").invoke(wifi) == true
        }.getOrDefault(false)
        paint(hotspotTile, hotspotOn, if (hotspotOn) "Đang phát" else "Tắt")

        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val slider = volume
        // Không kéo ngược thanh trượt khi người dùng đang chỉnh giữa hai nấc
        if (slider != null && (slider.value * max).roundToInt() != audio.getStreamVolume(AudioManager.STREAM_MUSIC)) {
            slider.value = audio.getStreamVolume(AudioManager.STREAM_MUSIC) / max.toFloat()
        }
        brightness?.value = systemInt(Settings.System.SCREEN_BRIGHTNESS, 128) / 255f
        val auto = systemInt(Settings.System.SCREEN_BRIGHTNESS_MODE, 0) == 1
        autoBrightness?.background = rounded(if (auto) R.color.accent_cyan else R.color.track, 23)
        autoBrightness?.setTextColor(if (auto) Color.WHITE else ContextCompat.getColor(ctx, R.color.text_primary))
    }

    @Suppress("DEPRECATION")
    private fun wifiName(): String {
        val ssid = runCatching { wifi?.connectionInfo?.ssid }.getOrNull().orEmpty().trim('"')
        if (ssid.isNotBlank() && !ssid.startsWith("<")) return ssid
        val connected = runCatching {
            connectivity?.getNetworkInfo(ConnectivityManager.TYPE_WIFI)?.isConnected == true
        }.getOrDefault(false)
        return if (connected) "Đã kết nối" else "Chưa kết nối"
    }

    private fun isDataOn(): Boolean = runCatching { telephony?.isDataEnabled == true }.getOrDefault(false)

    private fun systemInt(key: String, fallback: Int): Int =
        runCatching { Settings.System.getInt(app.contentResolver, key, fallback) }.getOrDefault(fallback)

    // ---------------------------------------------------------------- Thao tác

    @Suppress("DEPRECATION")
    private fun toggleWifi() {
        val target = wifi?.isWifiEnabled != true
        val done = runCatching { wifi?.setWifiEnabled(target) == true }.getOrDefault(false)
        if (done) refreshSoon(700L) else openScreen(Settings.ACTION_WIFI_SETTINGS)
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun toggleBluetooth() {
        val adapter = bluetooth ?: return
        val done = runCatching { if (adapter.isEnabled) adapter.disable() else adapter.enable() }.getOrDefault(false)
        if (done) refreshSoon(900L) else openScreen(Settings.ACTION_BLUETOOTH_SETTINGS)
    }

    private fun toggleData() {
        val target = !isDataOn()
        renderSoon(1200L)
        val done = isSystem && runCatching {
            TelephonyManager::class.java
                .getMethod("setDataEnabled", java.lang.Boolean.TYPE)
                .invoke(telephony, target)
        }.isSuccess
        if (done) refreshSoon(900L) else openScreen(Settings.ACTION_DATA_ROAMING_SETTINGS)
    }

    private fun setVolume(value: Float) {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val level = (value * max).roundToInt()
        if (level == audio.getStreamVolume(AudioManager.STREAM_MUSIC)) return
        runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0) }
    }

    private fun setBrightness(value: Float) {
        if (!canWriteSettings()) return
        runCatching {
            if (systemInt(Settings.System.SCREEN_BRIGHTNESS_MODE, 0) == 1) {
                Settings.System.putInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, 0)
                refreshSoon(300L)
            }
            Settings.System.putInt(
                app.contentResolver, Settings.System.SCREEN_BRIGHTNESS, (value * 255).roundToInt().coerceAtLeast(5)
            )
        }
    }

    private fun toggleAutoBrightness() {
        if (!canWriteSettings()) return
        val next = if (systemInt(Settings.System.SCREEN_BRIGHTNESS_MODE, 0) == 1) 0 else 1
        runCatching { Settings.System.putInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, next) }
        refreshSoon(0L)
    }

    private fun canWriteSettings(): Boolean {
        if (isSystem || Settings.System.canWrite(app)) return true
        openScreen(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${app.packageName}"))
        return false
    }

    private fun openScreen(action: String, data: Uri? = null) {
        close()
        val opened = runCatching {
            ctx.startActivity(Intent(action).setData(data).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        if (!opened) {
            runCatching { ctx.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    // ---------------------------------------------------------------- Tiện ích

    private fun column() = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    private fun rowParams() = LinearLayout.LayoutParams(MATCH, dp(76)).apply { topMargin = dp(12) }

    private fun message(value: String): TextView = label(value, 15f, R.color.text_secondary, false).apply {
        gravity = Gravity.CENTER
        setPadding(0, dp(90), 0, dp(16))
    }

    private fun label(value: String, sp: Float, color: Int, bold: Boolean): TextView = TextView(ctx).apply {
        text = value
        textSize = sp
        setTextColor(ContextCompat.getColor(ctx, color))
        ellipsize = android.text.TextUtils.TruncateAt.END
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(ContextCompat.getColor(ctx, color))
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        const val ACTION_DATA_USAGE = "android.settings.DATA_USAGE_SETTINGS"
        const val ACTION_TETHER = "android.settings.TETHER_SETTINGS"
    }
}
