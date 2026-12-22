package vn.maylauncher.car.ui

import android.annotation.SuppressLint
import android.app.Notification
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import vn.maylauncher.car.R
import vn.maylauncher.car.core.LauncherPrefs
import vn.maylauncher.car.media.MayNotificationListenerService
import vn.maylauncher.car.media.MediaInfo
import vn.maylauncher.car.telemetry.TpmsHub
import vn.maylauncher.car.telemetry.WeatherNow
import vn.maylauncher.car.ui.glass.Glass
import vn.maylauncher.car.ui.glass.GlassStyle
import kotlin.math.roundToInt

/**
 * Màn phụ: ẩn các khung app, để trống ảnh nền và chỉ hiện các thẻ người dùng chọn.
 * Mỗi thẻ nằm trên lưới [COLS] x [ROWS] ô, vị trí và cỡ do người dùng kéo trong chế độ sắp xếp.
 */
class Dashboard(
    private val container: FrameLayout,
    private val prefs: LauncherPrefs,
    private val tpms: TpmsHub,
    private val actions: Actions
) {
    enum class Card(val id: String, val label: String, val w: Int, val h: Int) {
        CLOCK("clock", "Đồng hồ và tốc độ", 4, 3),
        WEATHER("weather", "Thời tiết", 4, 3),
        CALENDAR("calendar", "Lịch", 4, 5),
        MUSIC("music", "Nhạc", 4, 3),
        NOTIFICATIONS("notifications", "Thông báo", 4, 4),
        TPMS("tpms", "Áp suất lốp", 4, 3)
    }

    /** [key] là mã thẻ có sẵn, hoặc "w" kèm mã widget Android. */
    private class Cell(val key: String, var x: Int, var y: Int, var w: Int, var h: Int) {
        val widgetId: Int? get() = if (key.startsWith("w") && key != Card.WEATHER.id) key.drop(1).toIntOrNull() else null

        fun hits(ox: Int, oy: Int, ow: Int, oh: Int): Boolean =
            x < ox + ow && ox < x + w && y < oy + oh && oy < y + h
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
        fun widgetView(id: Int, widthDp: Int, heightDp: Int): View?
        fun pickWidget()
        fun deleteWidget(id: Int)
        fun onDashboardLayoutChanged()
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

    private val cells = ArrayList<Cell>()
    private val holders = HashMap<Cell, FrameLayout>()
    private var grid: FrameLayout? = null
    private var ghost: View? = null
    private var gridW = 0
    private var gridH = 0
    var isEditing = false
        private set

    fun open(width: Int, height: Int, edit: Boolean = false) {
        gridW = width
        gridH = height
        isEditing = edit
        cells.clear()
        cells.addAll(load(prefs))
        container.visibility = View.VISIBLE
        MayNotificationListenerService.listeners.add(noticeListener)
        rebuild()
    }

    fun setEditing(value: Boolean) {
        if (isEditing == value) return
        isEditing = value
        rebuild()
    }

    private fun rebuild() {
        container.removeAllViews()
        holders.clear()
        forgetViews()
        val board = FrameLayout(ctx)
        grid = board
        container.addView(board, FrameLayout.LayoutParams(MATCH, MATCH))
        if (isEditing) board.setBackgroundColor(Color.argb(70, 0, 0, 0))
        board.setOnLongClickListener {
            setEditing(true)
            true
        }
        val mark = View(ctx)
        mark.visibility = View.GONE
        board.addView(mark)
        ghost = mark
        cells.forEach { addHolder(it) }
        if (isEditing) addToolbar(board) else if (cells.isEmpty()) {
            board.addView(text(17f, R.color.text_primary, true).apply {
                text = "Giữ vào đây để thêm thẻ"
                gravity = Gravity.CENTER
                background = Glass.plain(ctx, GlassStyle.PANEL, 22f)
                setPadding(dp(24), dp(16), dp(24), dp(16))
            }, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
        }
        onTime()
        onSpeed(actions.speed())
        onMedia(actions.currentMedia())
        renderNotices()
        refreshWeather()
    }

    // ---------------------------------------------------------------- Lưới

    private fun cellW(): Float = gridW / COLS.toFloat()

    private fun cellH(): Float = gridH / ROWS.toFloat()

    private fun params(x: Int, y: Int, w: Int, h: Int): FrameLayout.LayoutParams {
        val gap = dp(4)
        val left = (x * cellW()).roundToInt()
        val top = (y * cellH()).roundToInt()
        val right = ((x + w) * cellW()).roundToInt()
        val bottom = ((y + h) * cellH()).roundToInt()
        // Thẻ sát mép thì áp sát mép, giữa hai thẻ hở 8dp
        val l = if (x == 0) 0 else gap
        val t = if (y == 0) 0 else gap
        val r = if (x + w == COLS) 0 else gap
        val b = if (y + h == ROWS) 0 else gap
        return FrameLayout.LayoutParams(right - left - l - r, bottom - top - t - b).apply {
            leftMargin = left + l
            topMargin = top + t
        }
    }

    private fun contentOf(cell: Cell): View? {
        val id = cell.widgetId
        if (id == null) return Card.values().firstOrNull { it.id == cell.key }?.let { build(it) }
        val size = params(cell.x, cell.y, cell.w, cell.h)
        val inner = dp(8)
        val view = actions.widgetView(
            id, ((size.width - 2 * inner) / density).toInt(), ((size.height - 2 * inner) / density).toInt()
        ) ?: return null
        (view.parent as? ViewGroup)?.removeView(view)
        val frame = card()
        frame.setPadding(inner, inner, inner, inner)
        frame.addView(view, LinearLayout.LayoutParams(MATCH, MATCH))
        return frame
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addHolder(cell: Cell) {
        val board = grid ?: return
        val content = contentOf(cell) ?: text(14f, R.color.text_secondary, false).apply {
            text = "Widget không còn"
            gravity = Gravity.CENTER
            background = Glass.plain(ctx, GlassStyle.PANEL, 22f)
        }
        val holder = FrameLayout(ctx)
        holder.addView(content, FrameLayout.LayoutParams(MATCH, MATCH))
        content.setOnLongClickListener {
            setEditing(true)
            true
        }
        if (isEditing) {
            val cover = View(ctx)
            cover.background = outline(0, 2)
            cover.setOnTouchListener(Drag(cell, holder, resize = false))
            holder.addView(cover, FrameLayout.LayoutParams(MATCH, MATCH))
            val handle = ImageView(ctx)
            handle.setImageResource(R.drawable.ic_resize)
            handle.imageTintList = ColorStateList.valueOf(Color.WHITE)
            handle.setPadding(dp(11), dp(11), dp(11), dp(11))
            handle.background = Glass.button(ctx, active = true, radiusDp = 16f)
            handle.setOnTouchListener(Drag(cell, holder, resize = true))
            holder.addView(handle, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.BOTTOM or Gravity.END))
            val remove = ImageView(ctx)
            remove.setImageResource(R.drawable.ic_close)
            remove.setPadding(dp(11), dp(11), dp(11), dp(11))
            remove.background = Glass.button(ctx, radiusDp = 16f)
            remove.contentDescription = "Gỡ thẻ"
            remove.setOnClickListener { removeCell(cell) }
            holder.addView(remove, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END))
        }
        holders[cell] = holder
        board.addView(holder, params(cell.x, cell.y, cell.w, cell.h))
    }

    private fun addToolbar(board: FrameLayout) {
        val bar = LinearLayout(ctx)
        bar.background = Glass.plain(ctx, GlassStyle.PANEL, 26f)
        bar.setPadding(dp(8), dp(8), dp(8), dp(8))
        fun button(label: String, active: Boolean, onClick: () -> Unit) {
            val view = text(16f, if (active) R.color.on_accent else R.color.text_primary, true)
            view.text = label
            view.gravity = Gravity.CENTER
            view.setPadding(dp(22), 0, dp(22), 0)
            view.background = Glass.button(ctx, active, 20f)
            view.setOnClickListener { onClick() }
            bar.addView(view, LinearLayout.LayoutParams(WRAP, dp(48)).apply { marginEnd = dp(8) })
        }
        button("Thêm thẻ", false) { showAdd() }
        button("Xong", true) { setEditing(false) }
        board.addView(bar, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(16)
        })
    }

    private fun showAdd() {
        val missing = Card.values().filter { card -> cells.none { it.key == card.id } }
        val names = missing.map { it.label } + "Widget của ứng dụng khác"
        AlertDialog.Builder(ctx)
            .setTitle("Thêm thẻ")
            .setItems(names.toTypedArray()) { _, i ->
                val card = missing.getOrNull(i)
                val added = if (card != null) place(card.id, card.w, card.h) else true
                if (card == null) actions.pickWidget()
                if (!added) noRoom()
            }
            .show()
    }

    /** Thêm widget vừa chọn vào chỗ trống. Trả về false khi màn đã kín. */
    fun addWidget(id: Int): Boolean {
        if (!isOpen) {
            cells.clear()
            cells.addAll(load(prefs))
        }
        val done = place("w$id", 4, 3)
        if (!done) noRoom()
        return done
    }

    private fun noRoom() = Toast.makeText(ctx, "Hết chỗ. Thu nhỏ hoặc gỡ bớt một thẻ.", Toast.LENGTH_SHORT).show()

    private fun place(key: String, w: Int, h: Int): Boolean {
        for ((sw, sh) in listOf(w to h, 4 to 3, 3 to 3, 3 to 2, 2 to 2)) {
            for (y in 0..ROWS - sh) for (x in 0..COLS - sw) {
                if (cells.none { it.hits(x, y, sw, sh) }) {
                    val cell = Cell(key, x, y, sw, sh)
                    cells.add(cell)
                    save()
                    if (isOpen) rebuild()
                    return true
                }
            }
        }
        return false
    }

    private fun removeCell(cell: Cell) {
        cells.remove(cell)
        save()
        cell.widgetId?.let { actions.deleteWidget(it) }
        rebuild()
    }

    private fun save() {
        prefs.dashLayout = cells.joinToString(";") { "${it.key},${it.x},${it.y},${it.w},${it.h}" }.ifEmpty { "-" }
        actions.onDashboardLayoutChanged()
    }

    /** Đặt vào chỗ trống, hoặc đổi chỗ với đúng một thẻ khác nếu cả hai đều vừa. */
    private fun tryMove(cell: Cell, x: Int, y: Int, w: Int, h: Int, apply: Boolean): Boolean {
        val others = cells.filter { it !== cell && it.hits(x, y, w, h) }
        if (others.isEmpty()) {
            if (apply) {
                cell.x = x; cell.y = y; cell.w = w; cell.h = h
            }
            return true
        }
        val other = others.singleOrNull() ?: return false
        if (w != cell.w || h != cell.h) return false
        val nx = cell.x
        val ny = cell.y
        if (nx + other.w > COLS || ny + other.h > ROWS) return false
        if (nx < x + w && x < nx + other.w && ny < y + h && y < ny + other.h) return false
        if (cells.any { it !== cell && it !== other && it.hits(nx, ny, other.w, other.h) }) return false
        if (apply) {
            other.x = nx; other.y = ny
            cell.x = x; cell.y = y
        }
        return true
    }

    private inner class Drag(
        private val cell: Cell, private val holder: View, private val resize: Boolean
    ) : View.OnTouchListener {
        private var startX = 0f
        private var startY = 0f
        private var target = intArrayOf(0, 0, 0, 0)
        private var ok = true

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                    target = intArrayOf(cell.x, cell.y, cell.w, cell.h)
                    ok = true
                    ghost?.bringToFront()
                    holder.bringToFront()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startX
                    val dy = event.rawY - startY
                    if (resize) {
                        target[2] = (cell.w + dx / cellW()).roundToInt().coerceIn(2, COLS - cell.x)
                        target[3] = (cell.h + dy / cellH()).roundToInt().coerceIn(2, ROWS - cell.y)
                    } else {
                        holder.translationX = dx
                        holder.translationY = dy
                        target[0] = (cell.x + dx / cellW()).roundToInt().coerceIn(0, COLS - cell.w)
                        target[1] = (cell.y + dy / cellH()).roundToInt().coerceIn(0, ROWS - cell.h)
                    }
                    ok = tryMove(cell, target[0], target[1], target[2], target[3], apply = false)
                    showGhost()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    ghost?.visibility = View.GONE
                    holder.translationX = 0f
                    holder.translationY = 0f
                    if (ok && event.actionMasked == MotionEvent.ACTION_UP) {
                        tryMove(cell, target[0], target[1], target[2], target[3], apply = true)
                        save()
                        holders.forEach { (c, h) -> h.layoutParams = params(c.x, c.y, c.w, c.h) }
                    }
                    // Vị trí đổi nên phần kính nhoè phải vẽ lại cho khớp ảnh nền
                    holders.values.forEach { h ->
                        val content = (h as ViewGroup).getChildAt(0)
                        h.post { content.invalidate() }
                    }
                }
            }
            return true
        }

        private fun showGhost() {
            val mark = ghost ?: return
            mark.background = outline(if (ok) 0x5534C759 else 0x55FF3B30, 3)
            mark.layoutParams = params(target[0], target[1], target[2], target[3])
            mark.visibility = View.VISIBLE
        }
    }

    private fun outline(fill: Int, strokeDp: Int) = GradientDrawable().apply {
        cornerRadius = dp(22).toFloat()
        setColor(fill)
        setStroke(dp(strokeDp), Color.WHITE)
    }

    fun close() {
        MayNotificationListenerService.listeners.remove(noticeListener)
        container.removeCallbacks(noticeRunnable)
        container.visibility = View.GONE
        container.removeAllViews()
        holders.clear()
        grid = null
        ghost = null
        isEditing = false
        forgetViews()
    }

    private fun forgetViews() {
        clock = null; solar = null; lunar = null; speed = null
        art = null; song = null; artist = null; play = null
        weatherBox = null; notices = null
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

    companion object {
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        private const val COLS = 12
        private const val ROWS = 8

        private const val DEFAULT =
            "clock,0,0,4,3;music,0,3,4,5;weather,4,0,4,3;notifications,4,3,4,5;calendar,8,0,4,5;tpms,8,5,4,3"

        private fun load(prefs: LauncherPrefs): List<Cell> =
            prefs.dashLayout.ifBlank { DEFAULT }.split(";").mapNotNull { part ->
                val p = part.split(",")
                val n = p.drop(1).mapNotNull { it.toIntOrNull() }
                if (p.size != 5 || n.size != 4) null else Cell(p[0], n[0], n[1], n[2], n[3])
            }

        fun has(prefs: LauncherPrefs, card: Card): Boolean = load(prefs).any { it.key == card.id }

        fun hasWidgets(prefs: LauncherPrefs): Boolean = load(prefs).any { it.widgetId != null }
    }
}
