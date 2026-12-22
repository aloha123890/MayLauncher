package vn.maylauncher.car.ui

import android.app.Notification
import android.graphics.Color
import android.graphics.Typeface
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import vn.maylauncher.car.R
import vn.maylauncher.car.core.LauncherPrefs
import vn.maylauncher.car.media.MayNotificationListenerService
import vn.maylauncher.car.media.MediaInfo
import vn.maylauncher.car.telemetry.TpmsHub
import vn.maylauncher.car.telemetry.WeatherNow
import vn.maylauncher.car.ui.glass.Glass
import vn.maylauncher.car.ui.glass.GlassStyle

/** Màn phụ: ẩn các khung app, chỉ còn các thẻ thông tin. Dựng khi mở, gỡ khi đóng. */
class Dashboard(
    private val container: FrameLayout,
    private val prefs: LauncherPrefs,
    private val tpms: TpmsHub,
    private val actions: Actions
) {
    enum class Card(val id: String, val label: String, val minDp: Int) {
        CLOCK("clock", "Đồng hồ và tốc độ", 170),
        WEATHER("weather", "Thời tiết", 170),
        CALENDAR("calendar", "Lịch", 350),
        MUSIC("music", "Nhạc", 180),
        NOTIFICATIONS("notifications", "Thông báo", 200),
        TPMS("tpms", "Áp suất lốp", 230)
    }

    interface Actions {
        fun mediaPrevious()
        fun mediaPlayPause()
        fun mediaNext()
        fun currentMedia(): MediaInfo?
        fun clockText(): String
        fun solarText(): String
        fun lunarText(): String
        fun speed(): Int
        fun loadWeather(onReady: (WeatherNow?) -> Unit)
        fun chooseWeatherPlace()
        fun openCalendar(anchor: View)
        fun hasNotificationAccess(): Boolean
        fun openNotificationAccess()
        fun widgetView(id: Int): Pair<View, Int>?
    }

    private val ctx = container.context
    private val density = ctx.resources.displayMetrics.density
    private var clock: TextView? = null
    private var solar: TextView? = null
    private var lunar: TextView? = null
    private var speed: TextView? = null
    private var art: ImageView? = null
    private var song: TextView? = null
    private var artist: TextView? = null
    private var play: ImageButton? = null
    private var weatherBox: LinearLayout? = null
    private var notices: LinearLayout? = null
    private val noticeRunnable = Runnable { renderNotices() }
    private val noticeListener: () -> Unit = {
        container.removeCallbacks(noticeRunnable)
        container.postDelayed(noticeRunnable, 200L)
    }

    val isOpen: Boolean get() = container.visibility == View.VISIBLE

    fun open(width: Int, height: Int) {
        container.removeAllViews()
        container.visibility = View.VISIBLE
        val gap = dp(8)
        val items = ArrayList<Pair<View, Int>>()
        for (card in Card.values()) if (card.id in prefs.dashCards) items.add(build(card) to dp(card.minDp))
        for (id in prefs.dashWidgets) {
            val (view, minHeight) = actions.widgetView(id) ?: continue
            val frame = card()
            frame.setPadding(dp(8), dp(8), dp(8), dp(8))
            frame.addView(view, LinearLayout.LayoutParams(MATCH, MATCH))
            items.add(frame to minHeight.coerceIn(dp(150), dp(360)))
        }

        // Xếp mỗi thẻ vào cột đang ngắn nhất, rồi kéo các thẻ cho đầy chiều cao màn
        val count = if (width < dp(820)) 2 else 3
        val columns = List(count) { ArrayList<Pair<View, Int>>() }
        val used = IntArray(count)
        for (item in items) {
            val i = used.indices.minByOrNull { used[it] } ?: 0
            columns[i].add(item)
            used[i] += item.second + gap
        }
        val total = maxOf(height, (used.maxOrNull() ?: 0) - gap)
        val row = LinearLayout(ctx)
        columns.filter { it.isNotEmpty() }.forEachIndexed { index, column ->
            val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            val sum = column.sumOf { it.second }.coerceAtLeast(1)
            val free = total - gap * (column.size - 1)
            column.forEachIndexed { i, (view, min) ->
                box.addView(view, LinearLayout.LayoutParams(MATCH, (free.toLong() * min / sum).toInt()).apply {
                    if (i > 0) topMargin = gap
                })
            }
            row.addView(box, LinearLayout.LayoutParams(0, total, 1f).apply { if (index > 0) marginStart = gap })
        }
        val scroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(row, FrameLayout.LayoutParams(MATCH, total))
        }
        // Kính mờ lấy đúng vùng ảnh nền phía sau nên vẽ lại khi cuộn
        if (total > height) scroll.setOnScrollChangeListener { _, _, _, _, _ -> invalidateGlass(row) }
        container.addView(scroll, FrameLayout.LayoutParams(MATCH, MATCH))

        MayNotificationListenerService.listeners.add(noticeListener)
        onTime()
        onSpeed(actions.speed())
        onMedia(actions.currentMedia())
        renderNotices()
        refreshWeather()
    }

    fun close() {
        MayNotificationListenerService.listeners.remove(noticeListener)
        container.removeCallbacks(noticeRunnable)
        container.visibility = View.GONE
        container.removeAllViews()
        clock = null; solar = null; lunar = null; speed = null
        art = null; song = null; artist = null; play = null
        weatherBox = null; notices = null
    }

    private fun invalidateGlass(row: LinearLayout) {
        for (i in 0 until row.childCount) {
            val column = row.getChildAt(i) as ViewGroup
            for (k in 0 until column.childCount) column.getChildAt(k).invalidate()
        }
    }

    // ---------------------------------------------------------------- Cập nhật

    fun onTime() {
        clock?.text = actions.clockText()
        solar?.text = actions.solarText()
        lunar?.text = actions.lunarText()
    }

    fun onSpeed(kmh: Int) {
        speed?.text = kmh.toString()
    }

    fun onMedia(info: MediaInfo?) {
        song?.text = info?.title ?: ctx.getString(R.string.no_media_playing)
        artist?.text = info?.artist.orEmpty()
        if (info?.albumArt != null) art?.setImageBitmap(info.albumArt) else art?.setImageResource(R.drawable.ic_music)
        play?.setImageResource(if (info?.isPlaying == true) R.drawable.ic_pause else R.drawable.ic_play)
    }

    fun refreshWeather() {
        if (weatherBox != null) actions.loadWeather { renderWeather(it) }
    }

    // ---------------------------------------------------------------- Các thẻ

    private fun build(kind: Card): View = when (kind) {
        Card.CLOCK -> clockCard()
        Card.WEATHER -> card().also {
            it.gravity = Gravity.CENTER_VERTICAL
            it.setOnClickListener { actions.chooseWeatherPlace() }
            weatherBox = it
        }
        Card.CALENDAR -> card().also {
            val content = CalendarContent(ctx, null)
            it.addView(content.view, LinearLayout.LayoutParams(MATCH, MATCH))
            content.goToday()
        }
        Card.MUSIC -> musicCard()
        Card.NOTIFICATIONS -> card().also {
            it.setPadding(dp(12), dp(12), dp(12), dp(12))
            val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            notices = list
            it.addView(ScrollView(ctx).apply {
                isVerticalScrollBarEnabled = false
                addView(list)
            }, LinearLayout.LayoutParams(MATCH, MATCH))
        }
        Card.TPMS -> card().also {
            it.addView(TpmsView(ctx, tpms) { prefs.tpmsUnit }, LinearLayout.LayoutParams(MATCH, MATCH))
        }
    }

    private fun card(): LinearLayout {
        val view = LinearLayout(ctx)
        view.orientation = LinearLayout.VERTICAL
        view.background = Glass.surface(view, GlassStyle.CARD, 22f)
        view.setPadding(dp(18), dp(14), dp(18), dp(14))
        view.clipToOutline = true
        return view
    }

    private fun clockCard(): View {
        val box = card()
        box.gravity = Gravity.CENTER_VERTICAL
        val row = LinearLayout(ctx)
        row.gravity = Gravity.CENTER_VERTICAL
        val left = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val time = text(56f, R.color.text_primary, false)
        time.typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        time.includeFontPadding = false
        val day = text(15f, R.color.text_secondary, false)
        val moon = text(14f, R.color.accent_cyan, false)
        clock = time
        solar = day
        lunar = moon
        left.addView(time)
        left.addView(day)
        left.addView(moon)
        left.setOnClickListener { actions.openCalendar(left) }
        row.addView(left, LinearLayout.LayoutParams(0, WRAP, 1f))
        val right = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val kmh = text(52f, R.color.text_primary, false)
        kmh.typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
        kmh.includeFontPadding = false
        speed = kmh
        right.addView(kmh)
        right.addView(text(14f, R.color.text_secondary, true).apply { text = "km/h" })
        row.addView(right)
        box.addView(row, LinearLayout.LayoutParams(MATCH, WRAP))
        return box
    }

    private fun musicCard(): View {
        val box = card()
        val top = LinearLayout(ctx)
        top.gravity = Gravity.CENTER_VERTICAL
        val cover = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = Glass.plain(ctx, GlassStyle.BUTTON, 18f)
            clipToOutline = true
        }
        art = cover
        top.addView(cover, LinearLayout.LayoutParams(dp(72), dp(72)))
        val names = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val title = text(17f, R.color.text_primary, true).apply { maxLines = 2 }
        val by = text(14f, R.color.text_secondary, false).apply { maxLines = 1 }
        song = title
        artist = by
        names.addView(title)
        names.addView(by)
        top.addView(names, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = dp(14) })
        box.addView(top, LinearLayout.LayoutParams(MATCH, 0, 1f))

        val controls = LinearLayout(ctx)
        controls.gravity = Gravity.CENTER
        controls.addView(round(R.drawable.ic_prev, "Bài trước", false) { actions.mediaPrevious() }, square(52, 0))
        val center = round(R.drawable.ic_play, "Phát hoặc dừng", true) { actions.mediaPlayPause() }
        play = center
        controls.addView(center, square(60, 16))
        controls.addView(round(R.drawable.ic_next, "Bài sau", false) { actions.mediaNext() }, square(52, 16))
        box.addView(controls, LinearLayout.LayoutParams(MATCH, WRAP))
        return box
    }

    private fun renderWeather(now: WeatherNow?) {
        val box = weatherBox ?: return
        box.removeAllViews()
        if (now == null) {
            box.addView(text(16f, R.color.text_primary, true).apply {
                gravity = Gravity.CENTER
                text = "Chạm để chọn thành phố"
            }, LinearLayout.LayoutParams(MATCH, WRAP))
            return
        }
        val row = LinearLayout(ctx)
        row.gravity = Gravity.CENTER_VERTICAL
        row.addView(ImageView(ctx).apply { setImageResource(now.icon) }, LinearLayout.LayoutParams(dp(84), dp(84)))
        row.addView(text(50f, R.color.text_primary, false).apply {
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            text = "${now.temp}°"
        }, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(14) })
        val info = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        info.addView(text(16f, R.color.text_primary, true).apply { text = now.text; maxLines = 1; gravity = Gravity.END })
        info.addView(text(13f, R.color.text_secondary, false).apply { text = now.place; maxLines = 1; gravity = Gravity.END })
        info.addView(text(13f, R.color.text_secondary, false).apply {
            text = "${now.low}° / ${now.high}°  ·  Ẩm ${now.humidity}%"
            maxLines = 1
            gravity = Gravity.END
        })
        row.addView(info, LinearLayout.LayoutParams(0, WRAP, 1f))
        box.addView(row, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    private fun renderNotices() {
        val list = notices ?: return
        list.removeAllViews()
        if (!actions.hasNotificationAccess()) {
            list.addView(text(15f, R.color.accent_cyan, true).apply {
                text = "Cho phép đọc thông báo"
                gravity = Gravity.CENTER
                setPadding(0, dp(24), 0, dp(24))
                setOnClickListener { actions.openNotificationAccess() }
            }, LinearLayout.LayoutParams(MATCH, WRAP))
            return
        }
        val items = MayNotificationListenerService.current(8)
        if (items.isEmpty()) {
            list.addView(text(15f, R.color.text_secondary, false).apply {
                text = "Không có thông báo"
                gravity = Gravity.CENTER
                setPadding(0, dp(24), 0, dp(24))
            }, LinearLayout.LayoutParams(MATCH, WRAP))
            return
        }
        for (sbn in items) {
            val extras = sbn.notification.extras
            val row = LinearLayout(ctx).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = Glass.button(ctx, radiusDp = 16f)
                setPadding(dp(12), dp(9), dp(12), dp(9))
                setOnClickListener { runCatching { sbn.notification.contentIntent?.send() } }
                setOnLongClickListener {
                    MayNotificationListenerService.dismiss(sbn.key)
                    true
                }
            }
            val icon = ImageView(ctx)
            runCatching { icon.setImageDrawable(ctx.packageManager.getApplicationIcon(sbn.packageName)) }
            row.addView(icon, LinearLayout.LayoutParams(dp(34), dp(34)))
            val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(text(15f, R.color.text_primary, true).apply {
                maxLines = 1
                text = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: sbn.packageName
            })
            val body = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
            if (body.isNotBlank()) {
                texts.addView(text(13f, R.color.text_secondary, false).apply {
                    maxLines = 1
                    text = body
                })
            }
            row.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = dp(12) })
            list.addView(row, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(8) })
        }
    }

    // ---------------------------------------------------------------- Tiện ích

    private fun round(icon: Int, name: String, active: Boolean, onClick: () -> Unit) = ImageButton(ctx).apply {
        setImageResource(icon)
        background = Glass.button(ctx, active, 30f)
        if (active) imageTintList = ColorStateList.valueOf(Color.WHITE)
        contentDescription = name
        setOnClickListener { onClick() }
    }

    private fun square(size: Int, start: Int) =
        LinearLayout.LayoutParams(dp(size), dp(size)).apply { marginStart = dp(start) }

    private fun text(sp: Float, color: Int, bold: Boolean): TextView = TextView(ctx).apply {
        textSize = sp
        setTextColor(ContextCompat.getColor(ctx, color))
        ellipsize = android.text.TextUtils.TruncateAt.END
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
