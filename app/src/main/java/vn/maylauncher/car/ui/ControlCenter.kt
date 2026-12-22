package vn.maylauncher.car.ui

import android.annotation.SuppressLint
import android.app.Notification
import android.bluetooth.BluetoothAdapter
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
import android.provider.Settings
import android.service.notification.StatusBarNotification
import android.telephony.TelephonyManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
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
    private val notificationsRunnable = Runnable { showNotifications() }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refreshSoon(0L)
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
            addAction("android.media.VOLUME_CHANGED_ACTION")
        })
        MayNotificationListenerService.onChanged = {
            handler.removeCallbacks(notificationsRunnable)
            handler.postDelayed(notificationsRunnable, 120L)
        }
        refresh()
        showNotifications()

        view.translationY = -dp(60).toFloat()
        view.alpha = 0f
        view.animate().translationY(0f).alpha(1f).setDuration(180L).withLayer().start()
    }

    fun close() {
        val view = panel ?: return
        panel = null
        runCatching { app.unregisterReceiver(receiver) }
        MayNotificationListenerService.onChanged = null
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
        wifiTile = tile(row1, R.drawable.ic_wifi, "Wi-Fi", false, Settings.ACTION_WIFI_SETTINGS) { toggleWifi() }
        btTile = tile(row1, R.drawable.ic_bluetooth, "Bluetooth", true, Settings.ACTION_BLUETOOTH_SETTINGS) { toggleBluetooth() }
        dataTile = tile(row2, R.drawable.ic_signal, "Dữ liệu", false, Settings.ACTION_DATA_ROAMING_SETTINGS) { toggleData() }
        hotspotTile = tile(row2, R.drawable.ic_hotspot, "Điểm phát", true, ACTION_TETHER) { openScreen(ACTION_TETHER) }
        left.addView(row1, LinearLayout.LayoutParams(MATCH, dp(84)))
        left.addView(row2, LinearLayout.LayoutParams(MATCH, dp(84)).apply { topMargin = dp(12) })

        val vol = GlassSlider(ctx) { setVolume(it) }
        volume = vol
        left.addView(sliderRow(R.drawable.ic_volume, vol, null), rowParams())

        val auto = label("A", 17f, R.color.text_primary, true).apply {
            gravity = Gravity.CENTER
            contentDescription = "Độ sáng tự động"
            setOnClickListener { toggleAutoBrightness() }
        }
        autoBrightness = auto
        val bright = GlassSlider(ctx) { setBrightness(it) }
        brightness = bright
        left.addView(sliderRow(R.drawable.ic_brightness, bright, auto), rowParams())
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
        row: LinearLayout, icon: Int, title: String, last: Boolean, settingsAction: String, onClick: () -> Unit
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
                openScreen(settingsAction)
                true
            }
        }
        row.addView(root, LinearLayout.LayoutParams(0, MATCH, 1f).apply { if (!last) marginEnd = dp(12) })
        return Tile(root, badge, state)
    }

    private fun sliderRow(icon: Int, slider: GlassSlider, trailing: View?): View =
        LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = Glass.plain(ctx, GlassStyle.BUTTON, 24f)
            setPadding(dp(18), 0, dp(18), 0)
            val image = ImageView(ctx).apply { setImageResource(icon) }
            addView(image, LinearLayout.LayoutParams(dp(28), dp(28)))
            addView(slider, LinearLayout.LayoutParams(0, MATCH, 1f).apply { marginStart = dp(16) })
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

    private fun showNotifications() {
        val list = notifications ?: return
        if (!isOpen) return
        list.removeAllViews()
        list.setPadding(dp(14), dp(14), dp(14), dp(14))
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
        const val ACTION_TETHER = "android.settings.TETHER_SETTINGS"
    }
}
