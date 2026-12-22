package vn.maylauncher.car.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import vn.maylauncher.car.R
import kotlin.math.min

/** Giờ, ngày và Wi-Fi ở một chỗ cố định: xếp dọc trên dock trái, hoặc xếp ngang trên dock dưới và thanh trên cùng. */
class StatusStrip(
    private val ctx: Context,
    private val onTime: (View) -> Unit,
    private val onNetwork: () -> Unit
) {
    private val app = ctx.applicationContext
    private val wifi = app.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val network = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val density = ctx.resources.displayMetrics.density

    private var vertical = true
    private var clock: TextView? = null
    private var day: TextView? = null
    private var lunar: TextView? = null
    private var wifiIcon: WifiIcon? = null
    private var mobileIcon: ImageView? = null
    private var texts = Triple("", "", "")
    private var listening = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = showNetwork()
    }

    @Suppress("DEPRECATION")
    fun start() {
        if (!listening) {
            app.registerReceiver(receiver, IntentFilter().apply {
                addAction(WifiManager.RSSI_CHANGED_ACTION)
                addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
                addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
                addAction(ConnectivityManager.CONNECTIVITY_ACTION)
            })
            listening = true
        }
        showNetwork()
    }

    fun stop() {
        if (!listening) return
        listening = false
        runCatching { app.unregisterReceiver(receiver) }
    }

    fun build(vertical: Boolean): View {
        this.vertical = vertical
        val root = LinearLayout(ctx)
        root.orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        root.gravity = Gravity.CENTER

        val time = text(if (vertical) 22f else 26f, R.color.text_primary, true)
        val date = text(12f, R.color.text_primary, false)
        val moon = text(if (vertical) 11f else 12f, R.color.accent_cyan, false)
        clock = time
        day = date
        lunar = moon

        val icons = FrameLayout(ctx)
        val waves = WifiIcon(ctx)
        val bars = ImageView(ctx)
        bars.setImageResource(R.drawable.ic_signal)
        bars.visibility = View.GONE
        wifiIcon = waves
        mobileIcon = bars
        icons.addView(waves, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        icons.addView(bars, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        icons.contentDescription = "Mạng"
        icons.setOnClickListener { onNetwork() }

        val clockArea = LinearLayout(ctx)
        clockArea.setOnClickListener { onTime(it) }
        if (vertical) {
            clockArea.orientation = LinearLayout.VERTICAL
            clockArea.gravity = Gravity.CENTER_HORIZONTAL
            clockArea.addView(time)
            clockArea.addView(date)
            clockArea.addView(moon)
            root.addView(clockArea, LinearLayout.LayoutParams(WRAP, WRAP))
            root.addView(icons, LinearLayout.LayoutParams(dp(60), dp(36)))
        } else {
            clockArea.gravity = Gravity.CENTER_VERTICAL
            clockArea.addView(time)
            val dates = LinearLayout(ctx)
            dates.orientation = LinearLayout.VERTICAL
            dates.addView(date)
            dates.addView(moon)
            clockArea.addView(dates, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(12) })
            root.addView(icons, LinearLayout.LayoutParams(dp(48), dp(44)))
            root.addView(clockArea, LinearLayout.LayoutParams(WRAP, WRAP).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            })
        }
        setTime(texts.first, texts.second, texts.third)
        showNetwork()
        return root
    }

    /** [solar] dạng "Thứ Ba, 22/12/2026", [lunarDate] dạng "14/11 âm lịch". */
    fun setTime(time: String, solar: String, lunarDate: String) {
        texts = Triple(time, solar, lunarDate)
        clock?.text = time
        day?.text = if (vertical) shortDate(solar) else solar
        lunar?.text = if (vertical) lunarDate.replace(" âm lịch", " ÂL") else lunarDate
    }

    /** "Thứ Ba, 22/12/2026" thành "T3 22/12" cho vừa bề ngang dock. */
    private fun shortDate(solar: String): String {
        if (solar.isEmpty()) return ""
        val index = listOf("Hai", "Ba", "Tư", "Năm", "Sáu", "Bảy")
            .indexOfFirst { solar.startsWith("Thứ $it", ignoreCase = true) }
        val name = if (index >= 0) "T${index + 2}" else "CN"
        return "$name ${solar.substringAfter(", ").substringBeforeLast("/")}"
    }

    @Suppress("DEPRECATION")
    private fun showNetwork() {
        val caps = runCatching { network?.let { it.getNetworkCapabilities(it.activeNetwork) } }.getOrNull()
        val onWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val onMobile = !onWifi && caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        mobileIcon?.visibility = if (onMobile) View.VISIBLE else View.GONE
        wifiIcon?.visibility = if (onMobile) View.GONE else View.VISIBLE
        wifiIcon?.level = when {
            onWifi -> runCatching { WifiManager.calculateSignalLevel(wifi?.connectionInfo?.rssi ?: -60, 4) }.getOrDefault(3)
            caps != null -> 3 // mạng dây hoặc mạng qua hộp Android
            else -> -1
        }
    }

    private fun text(sp: Float, color: Int, bold: Boolean): TextView = TextView(ctx).apply {
        textSize = sp
        maxLines = 1
        includeFontPadding = false
        setPadding(0, dp(2), 0, 0)
        setTextColor(ContextCompat.getColor(ctx, color))
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    /** Biểu tượng Wi-Fi: số vạch đậm theo độ mạnh, gạch chéo khi không có mạng. */
    private class WifiIcon(context: Context) : View(context) {
        /** -1: không có mạng, 0..3: số vạch. */
        var level = -1
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val arc = RectF()

        init {
            paint.color = ContextCompat.getColor(context, R.color.icon)
            paint.strokeCap = Paint.Cap.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            val s = min(width, height).toFloat()
            val cx = width / 2f
            val cy = height / 2f + s * 0.30f
            paint.strokeWidth = s * 0.09f
            paint.style = Paint.Style.FILL
            paint.alpha = if (level >= 0) 255 else 80
            canvas.drawCircle(cx, cy, s * 0.075f, paint)
            paint.style = Paint.Style.STROKE
            for (i in 1..3) {
                val r = s * (0.06f + 0.19f * i)
                arc.set(cx - r, cy - r, cx + r, cy + r)
                paint.alpha = if (level >= i) 255 else 80
                canvas.drawArc(arc, 225f, 90f, false, paint)
            }
            if (level < 0) {
                paint.alpha = 255
                canvas.drawLine(cx - s * 0.32f, cy - s * 0.62f, cx + s * 0.32f, cy + s * 0.02f, paint)
            }
        }
    }

    private companion object {
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
