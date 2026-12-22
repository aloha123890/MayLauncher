package vn.maylauncher.car.ui

import android.annotation.SuppressLint
import android.app.Notification
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vn.maylauncher.car.R
import vn.maylauncher.car.core.CardImages
import vn.maylauncher.car.core.LauncherPrefs
import vn.maylauncher.car.media.MayNotificationListenerService
import vn.maylauncher.car.media.MediaInfo
import vn.maylauncher.car.telemetry.TpmsHub
import vn.maylauncher.car.telemetry.WeatherNow
import vn.maylauncher.car.ui.glass.Glass
import vn.maylauncher.car.ui.glass.GlassStyle
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Một vùng đặt thẻ tự do. Dùng cho hai nơi: màn phụ và cột tiện ích cạnh các khung app (xem [Zone]).
 * Thẻ đặt theo bước lưới mịn, được phép chồng lên nhau (ví dụ giờ đè lên ảnh xe).
 * Mỗi thẻ có khung, màu chữ và cỡ riêng.
 */
class Dashboard(
    private val zone: Zone,
    private val container: FrameLayout,
    pickerHost: FrameLayout,
    private val prefs: LauncherPrefs,
    private val tpms: TpmsHub,
    private val scope: CoroutineScope,
    private val actions: Actions
) {
    /** [cols] x [rows]: số bước lưới. */
    enum class Zone(val cols: Int, val rows: Int, val title: String) {
        SCREEN(48, 32, "Thêm vào màn phụ"),
        COLUMN(24, 48, "Chọn tiện ích cho cột")
    }

    /** [w], [h]: cỡ ban đầu trên màn phụ. [colH]: chiều cao ban đầu ở cột, rộng thì vừa cột. */
    enum class Card(val id: String, val label: String, val w: Int, val h: Int, val colH: Int) {
        CLOCK("clock", "Đồng hồ và ngày", 16, 9, 11),
        SPEED("speed", "Tốc độ", 8, 9, 10),
        WEATHER("weather", "Thời tiết", 18, 8, 9),
        CALENDAR("calendar", "Lịch tháng", 16, 20, 25),
        MUSIC("music", "Nhạc", 16, 11, 14),
        NOTIFICATIONS("notifications", "Thông báo", 16, 14, 18),
        TPMS("tpms", "Áp suất lốp", 16, 13, 14)
    }

    /**
     * [key]: mã thẻ có sẵn, "image" (ảnh người dùng), "car" (xe vẽ sẵn), "text", "app", hoặc "w" + mã widget.
     * [tone]: a tự động, l chữ trắng, d chữ đen. [scale]: cỡ theo %. [data]: tên ảnh, chữ hoặc mã ứng dụng.
     */
    private class Cell(
        val key: String, var x: Int, var y: Int, var w: Int, var h: Int,
        var framed: Boolean = false, var tone: String = "a", var scale: Int = 100, var data: String = ""
    ) {
        /** Màu chữ đang dùng, để biết khi nào phải dựng lại vì ảnh nền phía sau đã khác. */
        var night: Boolean? = null
        val isPicture: Boolean get() = key == "image" || key == "car"
        val widgetId: Int? get() = if (key.length > 1 && key[0] == 'w') key.drop(1).toIntOrNull() else null

        fun hits(ox: Int, oy: Int, ow: Int, oh: Int): Boolean =
            x < ox + ow && ox < x + w && y < oy + oh && oy < y + h

        fun encode(): String = listOf(
            key, x, y, w, h, if (framed) 1 else 0, tone, scale, URLEncoder.encode(data, "UTF-8")
        ).joinToString(",")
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
        fun hasGpsFix(): Boolean
        fun loadWeather(onReady: (WeatherNow?) -> Unit)
        fun chooseWeatherPlace()
        fun openCalendar(anchor: View)
        fun hasNotificationAccess(): Boolean
        fun openNotificationAccess()
        fun widgetView(id: Int, widthDp: Int, heightDp: Int): View?
        fun widgetProviders(): List<Pair<AppWidgetProviderInfo, String>>
        fun addWidget(info: AppWidgetProviderInfo, target: Dashboard)
        fun deleteWidget(id: Int)
        fun pickCardImage(target: Dashboard)
        fun pickAppFor(onPicked: (String) -> Unit)
        fun openApp(pkg: String)
        fun openWallpaperSettings()
        fun onDashboardLayoutChanged()
    }

    private val base: Context = container.context
    /** Context đang dùng để dựng: mỗi thẻ có màu chữ và cỡ riêng nên có context riêng. */
    private var ctx: Context = base
    private val density: Float get() = ctx.resources.displayMetrics.density
    private var frameless = false

    private var clock: TextView? = null
    private var solar: TextView? = null
    private var lunar: TextView? = null
    private var speed: TextView? = null
    private var speedUnit: TextView? = null
    private var art: ImageView? = null
    private var song: TextView? = null
    private var artist: TextView? = null
    private var play: ImageButton? = null
    private var weatherBox: LinearLayout? = null
    private var notices: LinearLayout? = null
    private var lastWeather: WeatherNow? = null

    private val cells = ArrayList<Cell>()
    private val holders = HashMap<Cell, FrameLayout>()
    private var board: FrameLayout? = null
    private var toolbar: View? = null
    private var selected: Cell? = null
    private var replacing: Cell? = null
    private var dragging = false
    private var gridW = 0
    private var gridH = 0
    var isEditing = false
        private set

    private val picker = WidgetPicker(pickerHost, scope) { rebuild() }

    private val toneRunnable = Runnable { retone() }

    init {
        // Vị trí thật chỉ biết sau khi bố cục xong, lúc đó mới chọn đúng màu chữ theo ảnh nền
        container.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            container.removeCallbacks(toneRunnable)
            container.postDelayed(toneRunnable, 120L)
        }
    }

    private val noticeRunnable = Runnable { renderNotices() }
    private val noticeListener: () -> Unit = {
        container.removeCallbacks(noticeRunnable)
        container.postDelayed(noticeRunnable, 200L)
    }

    val isOpen: Boolean get() = container.visibility == View.VISIBLE

    fun open(width: Int, height: Int, edit: Boolean = false) {
        gridW = width
        gridH = height
        isEditing = edit
        cells.clear()
        cells.addAll(load(prefs, zone))
        container.visibility = View.VISIBLE
        MayNotificationListenerService.listeners.add(noticeListener)
        rebuild()
    }

    /** Đổi cỡ vùng (kéo vách ngăn, đổi bố cục) mà không phải dựng lại thẻ. */
    fun resize(width: Int, height: Int) {
        if (!isOpen || (width == gridW && height == gridH)) return
        gridW = width
        gridH = height
        for ((cell, holder) in holders) holder.layoutParams = params(cell)
        redraw()
        showToolbar()
    }

    /** Vẽ lại mặt kính của các thẻ có khung khi vị trí hoặc ảnh nền đổi. */
    fun redraw() = holders.values.forEach { it.getChildAt(0)?.invalidate() }

    /** Dựng lại với màu, ảnh nền và dữ liệu mới. */
    fun refresh() {
        if (!picker.isOpen) rebuild()
    }

    fun stopEditing() {
        picker.close()
        setEditing(false)
    }

    private fun retone() {
        if (!isOpen || dragging) return
        for (cell in cells.toList()) {
            if (cell.night != null && cell.night != wantsNight(cell)) refreshCell(cell)
        }
    }

    fun close() {
        MayNotificationListenerService.listeners.remove(noticeListener)
        container.removeCallbacks(noticeRunnable)
        container.removeCallbacks(toneRunnable)
        isEditing = false
        dragging = false
        selected = null
        container.visibility = View.GONE
        picker.close()
        container.removeAllViews()
        holders.clear()
        board = null
        toolbar = null
        forgetViews()
    }

    /** Trả về true nếu phím Back đã được dùng ở đây. */
    fun onBack(): Boolean {
        if (picker.isOpen) {
            picker.close()
            return true
        }
        if (selected != null) {
            select(null)
            return true
        }
        if (isEditing) {
            setEditing(false)
            return true
        }
        return false
    }

    fun setEditing(value: Boolean) {
        if (isEditing == value) return
        isEditing = value
        selected = null
        rebuild()
    }

    private fun forgetViews() {
        clock = null
        solar = null
        lunar = null
        speed = null
        speedUnit = null
        art = null
        song = null
        artist = null
        play = null
        weatherBox = null
        notices = null
    }

    private fun rebuild() {
        if (!isOpen) return
        container.removeAllViews()
        holders.clear()
        forgetViews()
        val root = FrameLayout(base)
        board = root
        container.addView(root, FrameLayout.LayoutParams(MATCH, MATCH))
        if (isEditing) {
            root.setBackgroundColor(Color.argb(45, 0, 0, 0))
            root.setOnClickListener { select(null) }
        } else {
            root.setOnLongClickListener {
                setEditing(true)
                true
            }
        }
        cells.forEach { addHolder(it) }
        if (!isEditing && cells.isEmpty()) {
            root.addView(text(17f, R.color.text_primary, true).apply {
                text = "Giữ vào đây để thêm thẻ"
                background = Glass.plain(base, GlassStyle.PANEL, 22f)
                setPadding(dp(24), dp(16), dp(24), dp(16))
            }, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
        }
        showToolbar()
        fill()
        actions.loadWeather { renderWeather(it) }
    }

    /** Đổ dữ liệu đang có vào các thẻ vừa dựng. */
    private fun fill() {
        onTime()
        onSpeed(actions.speed(), actions.hasGpsFix())
        onMedia(actions.currentMedia())
        renderNotices()
        lastWeather?.let { renderWeather(it) }
    }

    // ---------------------------------------------------------------- Dựng từng thẻ

    private inline fun <T> within(context: Context, block: () -> T): T {
        val old = ctx
        ctx = context
        try {
            return block()
        } finally {
            ctx = old
        }
    }

    /** Vẽ thêm vào thẻ đã dựng trước đó, giữ đúng màu, cỡ và kiểu khung của thẻ ấy. */
    private fun later(view: View, block: () -> Unit) {
        val old = frameless
        frameless = view.tag == true
        within(view.context, block)
        frameless = old
    }

    /** Màu chữ theo nền phía sau thẻ, trừ khi người dùng tự chọn. */
    private fun wantsNight(cell: Cell): Boolean = when (cell.tone) {
        "l" -> true
        "d" -> false
        else -> if (cell.framed || cell.isPicture || cell.widgetId != null) !prefs.lightTheme else {
            val at = IntArray(2)
            container.getLocationInWindow(at)
            val p = params(cell)
            Glass.brightness(
                at[0] + p.leftMargin, at[1] + p.topMargin,
                at[0] + p.leftMargin + p.width, at[1] + p.topMargin + p.height
            ) < 0.56f
        }
    }

    private fun contextFor(night: Boolean, scale: Int): Context {
        val now = base.resources.configuration
        val config = Configuration()
        config.uiMode = (now.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
            (if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
        config.densityDpi = (now.densityDpi * scale / 100f).roundToInt()
        return ContextThemeWrapper(base, R.style.Theme_MayLauncher).apply { applyOverrideConfiguration(config) }
    }

    private fun params(cell: Cell): FrameLayout.LayoutParams {
        val cw = gridW / zone.cols.toFloat()
        val ch = gridH / zone.rows.toFloat()
        val left = (cell.x * cw).roundToInt()
        val top = (cell.y * ch).roundToInt()
        return FrameLayout.LayoutParams(
            ((cell.x + cell.w) * cw).roundToInt() - left, ((cell.y + cell.h) * ch).roundToInt() - top
        ).apply {
            leftMargin = left
            topMargin = top
        }
    }

    private fun contentOf(cell: Cell): View {
        val night = wantsNight(cell)
        cell.night = night
        frameless = !cell.framed
        val view = within(contextFor(night, cell.scale)) {
            val id = cell.widgetId
            val builtIn = Card.values().firstOrNull { it.id == cell.key }
            when {
                builtIn != null -> build(builtIn)
                id != null -> widgetCard(cell, id)
                cell.key == "text" -> textCard(cell)
                cell.key == "app" -> appCard(cell)
                else -> imageCard(cell)
            }
        }
        frameless = false
        return view
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addHolder(cell: Cell) {
        val root = board ?: return
        val holder = FrameLayout(base)
        val content = contentOf(cell)
        holder.addView(content, FrameLayout.LayoutParams(MATCH, MATCH))
        if (isEditing) {
            val cover = View(base)
            cover.background = outline(cell === selected)
            cover.setOnTouchListener(Drag(cell, resize = false))
            holder.addView(cover, FrameLayout.LayoutParams(MATCH, MATCH))
            if (cell === selected) {
                val handle = ImageView(base)
                handle.setImageResource(R.drawable.ic_resize)
                handle.imageTintList = ColorStateList.valueOf(Color.WHITE)
                handle.setPadding(dp(11), dp(11), dp(11), dp(11))
                handle.background = Glass.button(base, active = true, radiusDp = 16f)
                handle.setOnTouchListener(Drag(cell, resize = true))
                holder.addView(handle, FrameLayout.LayoutParams(dp(46), dp(46), Gravity.BOTTOM or Gravity.END))
            }
        } else {
            content.setOnLongClickListener {
                setEditing(true)
                true
            }
        }
        holders[cell] = holder
        root.addView(holder, params(cell))
    }

    /** Dựng lại đúng một thẻ, giữ nguyên thứ tự lớp. */
    private fun refreshCell(cell: Cell) {
        val root = board ?: return
        val old = holders[cell] ?: return
        val index = root.indexOfChild(old)
        root.removeView(old)
        addHolder(cell)
        val fresh = holders[cell] ?: return
        root.removeView(fresh)
        root.addView(fresh, index.coerceIn(0, root.childCount), params(cell))
        fill()
    }

    // ---------------------------------------------------------------- Sắp xếp

    private fun select(cell: Cell?) {
        val old = selected
        if (old === cell) return
        selected = cell
        if (old != null) refreshCell(old)
        if (cell != null) refreshCell(cell)
        showToolbar()
    }

    private inner class Drag(private val cell: Cell, private val resize: Boolean) : View.OnTouchListener {
        private val slop = ViewConfiguration.get(base).scaledTouchSlop
        private var startX = 0f
        private var startY = 0f
        private var from = intArrayOf(0, 0)
        private var moved = false

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragging = true
                    startX = event.rawX
                    startY = event.rawY
                    from = if (resize) intArrayOf(cell.w, cell.h) else intArrayOf(cell.x, cell.y)
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startX
                    val dy = event.rawY - startY
                    if (!moved && abs(dx) < slop && abs(dy) < slop) return true
                    moved = true
                    val sx = (dx * zone.cols / gridW).roundToInt()
                    val sy = (dy * zone.rows / gridH).roundToInt()
                    if (resize) {
                        cell.w = (from[0] + sx).coerceIn(4, zone.cols - cell.x)
                        cell.h = (from[1] + sy).coerceIn(3, zone.rows - cell.y)
                    } else {
                        cell.x = (from[0] + sx).coerceIn(0, zone.cols - cell.w)
                        cell.y = (from[1] + sy).coerceIn(0, zone.rows - cell.h)
                    }
                    holders[cell]?.layoutParams = params(cell)
                    if (cell.framed) (holders[cell]?.getChildAt(0))?.invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val changed = moved
                    dragging = false
                    // Dựng lại sau khi xong lượt chạm, vì view đang nhận chạm sẽ bị thay
                    container.post {
                        if (!isEditing) return@post
                        if (changed) save()
                        if (selected !== cell) select(cell) else if (changed) {
                            refreshCell(cell)
                            showToolbar()
                        }
                    }
                }
            }
            return true
        }
    }

    private fun outline(strong: Boolean) = GradientDrawable().apply {
        cornerRadius = dp(18).toFloat()
        setColor(if (strong) Color.argb(28, 255, 255, 255) else Color.TRANSPARENT)
        if (strong) setStroke(dp(3), Color.WHITE)
        else setStroke(dp(1), Color.argb(170, 255, 255, 255), dp(6).toFloat(), dp(5).toFloat())
    }

    private fun showToolbar() {
        val root = board ?: return
        toolbar?.let { root.removeView(it) }
        toolbar = null
        if (!isEditing) return
        val views = ArrayList<View>()
        fun button(label: String, active: Boolean = false, onClick: () -> Unit) {
            val view = text(15f, if (active) R.color.on_accent else R.color.text_primary, true)
            view.text = label
            view.gravity = Gravity.CENTER
            view.setPadding(dp(16), 0, dp(16), 0)
            view.background = Glass.button(base, active, 20f)
            view.setOnClickListener { onClick() }
            views.add(view)
        }
        val cell = selected
        if (cell == null) {
            if (cells.isNotEmpty()) views.add(text(14f, R.color.text_secondary, false).apply {
                text = "Chạm một thẻ để đổi"
                gravity = Gravity.CENTER
                setPadding(dp(10), 0, dp(6), 0)
            })
            button("Thêm") { showPicker(null) }
            button("Hình nền") { actions.openWallpaperSettings() }
        } else {
            button("Đổi thẻ") { showPicker(cell) }
            button(if (cell.framed) "Bỏ khung" else "Thêm khung") { change(cell) { framed = !framed } }
            if (!cell.isPicture && cell.widgetId == null) {
                val name = when (cell.tone) {
                    "l" -> "Chữ trắng"
                    "d" -> "Chữ đen"
                    else -> "Chữ tự động"
                }
                button(name) { change(cell) { tone = if (tone == "a") "l" else if (tone == "l") "d" else "a" } }
                button("A−") { change(cell) { scale = (scale - 10).coerceAtLeast(50) } }
                button("A+") { change(cell) { scale = (scale + 10).coerceAtMost(250) } }
            }
            if (cell.key == "text") button("Sửa chữ") { askText(cell.data) { value -> change(cell) { data = value } } }
            if (cell.key == "car") button("Đổi màu") { change(cell) { data = CARS[(CARS.indexOf(data) + 1) % CARS.size] } }
            button("Lên trên") {
                cells.remove(cell)
                cells.add(cell)
                save()
                rebuild()
            }
            button("Gỡ") { remove(cell) }
        }
        button("Xong", active = true) { setEditing(false) }

        val bar = LinearLayout(base)
        bar.orientation = LinearLayout.VERTICAL
        bar.setPadding(dp(8), dp(8), 0, 0)
        fun newLine() = LinearLayout(base).also { bar.addView(it, LinearLayout.LayoutParams(WRAP, WRAP)) }
        val room = gridW - dp(24)
        var line = newLine()
        var used = 0
        for (view in views) {
            view.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            val need = view.measuredWidth + dp(8)
            if (used > 0 && used + need > room) {
                line = newLine()
                used = 0
            }
            line.addView(view, LinearLayout.LayoutParams(WRAP, dp(46)).apply {
                marginEnd = dp(8)
                bottomMargin = dp(8)
            })
            used += need
        }
        val frame = FrameLayout(base)
        frame.background = Glass.plain(base, GlassStyle.PANEL, 26f)
        frame.clipToOutline = true
        frame.isClickable = true
        frame.addView(bar)
        // Thẻ đang chọn nằm phía dưới thì đưa thanh lên trên cho khỏi che
        val low = cell != null && cell.y + cell.h / 2 > zone.rows / 2
        val gravity = (if (low) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL
        root.addView(frame, FrameLayout.LayoutParams(WRAP, WRAP, gravity).apply {
            topMargin = dp(12)
            bottomMargin = dp(12)
        })
        toolbar = frame
    }

    private fun change(cell: Cell, edit: Cell.() -> Unit) {
        cell.edit()
        save()
        refreshCell(cell)
        showToolbar()
    }

    private fun remove(cell: Cell) {
        cells.remove(cell)
        selected = null
        save()
        discard(cell)
        rebuild()
    }

    /** Dọn widget hoặc ảnh đi kèm thẻ vừa bỏ. */
    private fun discard(cell: Cell) {
        cell.widgetId?.let { actions.deleteWidget(it) }
        if (cell.key == "image") CardImages.delete(base, cell.data)
    }

    private fun save() {
        val value = cells.joinToString(";") { it.encode() }.ifEmpty { "-" }
        if (zone == Zone.SCREEN) prefs.dashLayout = value else prefs.columnLayout = value
        actions.onDashboardLayoutChanged()
    }

    // ---------------------------------------------------------------- Thêm thẻ

    /** Cỡ ban đầu theo vùng: màn phụ rộng, cột thì hẹp và cao. */
    private fun make(key: String, w: Int, h: Int, colW: Int, colH: Int, data: String = ""): Cell =
        if (zone == Zone.SCREEN) Cell(key, 0, 0, w, h, data = data)
        else Cell(key, 0, 0, colW, colH, scale = 90, data = data)

    private fun make(card: Card): Cell = make(card.id, card.w, card.h, zone.cols, card.colH)

    /** [target]: thẻ sẽ được thay tại chỗ; null là thêm thẻ mới. */
    private fun showPicker(target: Cell?) {
        replacing = target
        val mine = "May Launcher"
        val entries = ArrayList<WidgetPicker.Entry>()
        for (card in Card.values()) {
            if (cells.any { it.key == card.id }) continue
            val shot = snapshot(card)
            entries.add(WidgetPicker.Entry(card.label, mine, null, { shot }) { add(make(card)) })
        }
        // Chụp hình xem trước đã dựng các thẻ tạm nên phải nối lại dữ liệu với thẻ thật
        entries.add(WidgetPicker.Entry("Xe của tôi", mine, null, { ContextCompat.getDrawable(it, R.drawable.car_blue) }) {
            add(make("car", 24, 13, 24, 11, "blue"))
        })
        entries.add(WidgetPicker.Entry("Ảnh từ máy", "Ảnh xe, logo, ảnh gia đình...", null, { icon(R.drawable.ic_image) }) {
            actions.pickCardImage(this)
        })
        entries.add(WidgetPicker.Entry("Dòng chữ", "Tên, câu yêu thích", null, { textSample() }) {
            askText("") { value -> add(make("text", 20, 6, 24, 6, value)) }
        })
        entries.add(WidgetPicker.Entry("Lối tắt ứng dụng", mine, null, { icon(R.drawable.ic_dock_apps) }) {
            actions.pickAppFor { pkg -> add(make("app", 6, 7, 8, 9, pkg)) }
        })
        for ((info, appName) in actions.widgetProviders()) {
            val label = info.loadLabel(base.packageManager).orEmpty()
            entries.add(WidgetPicker.Entry(label, appName, info, { c ->
                info.loadPreviewImage(c, 0) ?: info.loadIcon(c, c.resources.displayMetrics.densityDpi)
            }) { actions.addWidget(info, this) })
        }
        picker.open(if (target == null) zone.title else "Đổi thẻ", entries)
    }

    private fun icon(res: Int): Drawable? = ContextCompat.getDrawable(contextFor(true, 150), res)

    private fun textSample(): Drawable = draw(dp(220), dp(90)) { canvas ->
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.WHITE
        paint.textSize = dp(34).toFloat()
        paint.textAlign = android.graphics.Paint.Align.CENTER
        paint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        canvas.drawText("Chữ của bạn", canvas.width / 2f, canvas.height * 0.62f, paint)
    }

    private fun draw(w: Int, h: Int, block: (Canvas) -> Unit): Drawable {
        val bmp = Bitmap.createBitmap(w.coerceAtLeast(1), h.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        block(Canvas(bmp))
        return BitmapDrawable(base.resources, bmp)
    }

    /** Hình xem trước là chính thẻ đó với dữ liệu đang có. */
    private fun snapshot(card: Card): Drawable? = runCatching {
        val size = make(card)
        val w = gridW * size.w / zone.cols
        val h = gridH * size.h / zone.rows
        frameless = true
        val view = within(contextFor(true, size.scale)) { build(card) }
        frameless = false
        fill()
        if (card == Card.WEATHER && lastWeather == null) renderWeather(null)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, w, h)
        val shot = draw(w / 2, h / 2) { canvas ->
            canvas.scale(0.5f, 0.5f)
            view.draw(canvas)
        }
        shot
    }.getOrNull().also { frameless = false }

    private fun add(cell: Cell) {
        val old = replacing?.takeIf { it in cells }
        replacing = null
        if (old != null) {
            cell.x = old.x
            cell.y = old.y
            cell.w = old.w
            cell.h = old.h
            cell.framed = old.framed
            cells[cells.indexOf(old)] = cell
            discard(old)
        } else {
            placeFree(cell)
            cells.add(cell)
        }
        save()
        selected = if (isEditing) cell else null
        rebuild()
    }

    /** Tìm chỗ trống trước; màn đã kín thì đặt giữa, người dùng tự kéo. */
    private fun placeFree(cell: Cell) {
        for (y in 0..zone.rows - cell.h) {
            for (x in 0..zone.cols - cell.w) {
                if (cells.none { it.hits(x, y, cell.w, cell.h) }) {
                    cell.x = x
                    cell.y = y
                    return
                }
            }
        }
        cell.x = (zone.cols - cell.w) / 2
        cell.y = (zone.rows - cell.h) / 2
    }

    fun addWidgetId(id: Int) = addFromOutside(make("w$id", 16, 11, 24, 14))

    fun addImage(name: String) = addFromOutside(make("image", 22, 14, 24, 14, name))

    private fun addFromOutside(cell: Cell) {
        if (!isOpen) {
            cells.clear()
            cells.addAll(load(prefs, zone))
        }
        add(cell)
    }

    private fun askText(current: String, onDone: (String) -> Unit) {
        val input = EditText(base)
        input.setText(current)
        input.hint = "Nhập chữ"
        val box = FrameLayout(base)
        box.setPadding(dp(24), dp(8), dp(24), 0)
        box.addView(input)
        AlertDialog.Builder(base)
            .setTitle("Dòng chữ")
            .setView(box)
            .setNegativeButton("Huỷ", null)
            .setPositiveButton("Xong") { _, _ ->
                val value = input.text.toString().trim()
                if (value.isNotEmpty()) onDone(value)
            }
            .show()
    }

    // ---------------------------------------------------------------- Cập nhật

    fun onTime() {
        clock?.text = actions.clockText()
        solar?.text = actions.solarText()
        lunar?.text = actions.lunarText()
    }

    fun onSpeed(kmh: Int, hasFix: Boolean) {
        speed?.text = kmh.toString()
        speedUnit?.text = if (hasFix) "km/h" else "Đang tìm GPS"
    }

    fun onMedia(info: MediaInfo?) {
        val locked = info == null && !actions.hasNotificationAccess()
        song?.text = info?.title ?: base.getString(R.string.no_media_playing)
        artist?.let {
            it.text = if (locked) base.getString(R.string.grant_media_access) else info?.artist.orEmpty()
            it.setTextColor(ContextCompat.getColor(it.context, if (locked) R.color.accent_cyan else R.color.text_secondary))
        }
        val cover = info?.albumArt
        if (cover != null) art?.setImageBitmap(cover) else art?.setImageResource(R.drawable.ic_music)
        play?.setImageResource(if (info?.isPlaying == true) R.drawable.ic_pause else R.drawable.ic_play)
    }

    /** Gọi khi quay lại launcher: quyền đọc nhạc và thông báo có thể vừa được bật. */
    fun onAccessChanged() {
        onMedia(actions.currentMedia())
        renderNotices()
    }

    fun refreshWeather() {
        if (weatherBox != null) actions.loadWeather { renderWeather(it) }
    }

    // ---------------------------------------------------------------- Nội dung thẻ

    private fun build(kind: Card): View = when (kind) {
        Card.CLOCK -> clockCard()
        Card.SPEED -> speedCard()
        Card.WEATHER -> card().also {
            it.gravity = Gravity.CENTER_VERTICAL
            it.setOnClickListener { actions.chooseWeatherPlace() }
            it.tag = frameless
            weatherBox = it
        }
        Card.CALENDAR -> card().also {
            val content = CalendarContent(ctx, null)
            it.addView(content.view, LinearLayout.LayoutParams(MATCH, MATCH))
            content.goToday()
        }
        Card.MUSIC -> musicCard()
        Card.NOTIFICATIONS -> card().also {
            val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            list.tag = frameless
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
        if (frameless) {
            view.setPadding(dp(8), dp(6), dp(8), dp(6))
        } else {
            view.background = Glass.surface(view, GlassStyle.CARD, 22f)
            view.setPadding(dp(18), dp(14), dp(18), dp(14))
            view.clipToOutline = true
        }
        return view
    }

    private fun clockCard(): View {
        val box = card()
        box.gravity = Gravity.CENTER_VERTICAL
        val time = text(72f, R.color.text_primary, false)
        time.typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        time.includeFontPadding = false
        time.maxLines = 1
        val day = text(18f, R.color.text_primary, false)
        val moon = text(16f, R.color.accent_cyan, false)
        clock = time
        solar = day
        lunar = moon
        box.addView(time)
        box.addView(day)
        box.addView(moon)
        box.setOnClickListener { actions.openCalendar(box) }
        return box
    }

    private fun speedCard(): View {
        val box = card()
        box.gravity = Gravity.CENTER
        val kmh = text(72f, R.color.text_primary, false)
        kmh.typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
        kmh.includeFontPadding = false
        speed = kmh
        box.addView(kmh, LinearLayout.LayoutParams(WRAP, WRAP))
        val unit = text(16f, R.color.text_secondary, true)
        speedUnit = unit
        box.addView(unit, LinearLayout.LayoutParams(WRAP, WRAP))
        return box
    }

    private fun widgetCard(cell: Cell, id: Int): View {
        val size = params(cell)
        val pad = if (cell.framed) dp(8) else 0
        val real = base.resources.displayMetrics.density
        val view = actions.widgetView(
            id, ((size.width - 2 * pad) / real).toInt(), ((size.height - 2 * pad) / real).toInt()
        ) ?: return text(14f, R.color.text_secondary, false).apply {
            text = "Widget không còn"
            gravity = Gravity.CENTER
        }
        (view.parent as? ViewGroup)?.removeView(view)
        val frame = card()
        frame.setPadding(pad, pad, pad, pad)
        frame.addView(view, LinearLayout.LayoutParams(MATCH, MATCH))
        return frame
    }

    private fun textCard(cell: Cell): View {
        val box = card()
        box.gravity = Gravity.CENTER
        val view = text(34f, R.color.text_primary, true)
        view.text = cell.data
        view.gravity = Gravity.CENTER
        box.addView(view, LinearLayout.LayoutParams(MATCH, WRAP))
        return box
    }

    private fun appCard(cell: Cell): View {
        val box = card()
        box.gravity = Gravity.CENTER
        val pm = base.packageManager
        val icon = ImageView(ctx)
        val name = text(14f, R.color.text_primary, false)
        name.maxLines = 1
        name.gravity = Gravity.CENTER
        runCatching {
            icon.setImageDrawable(pm.getApplicationIcon(cell.data))
            name.text = pm.getApplicationLabel(pm.getApplicationInfo(cell.data, 0))
        }.onFailure { name.text = "Đã gỡ" }
        box.addView(icon, LinearLayout.LayoutParams(MATCH, 0, 1f))
        box.addView(name, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(4) })
        box.setOnClickListener { actions.openApp(cell.data) }
        return box
    }

    private fun imageCard(cell: Cell): View {
        val box = card()
        if (!cell.framed) box.setPadding(0, 0, 0, 0)
        val image = ImageView(ctx)
        image.scaleType = ImageView.ScaleType.FIT_CENTER
        box.addView(image, LinearLayout.LayoutParams(MATCH, MATCH))
        if (cell.key == "car") {
            image.setImageResource(
                when (cell.data) {
                    "red" -> R.drawable.car_red
                    "white" -> R.drawable.car_white
                    "gray" -> R.drawable.car_gray
                    else -> R.drawable.car_blue
                }
            )
        } else {
            val size = params(cell)
            scope.launch {
                val bmp = withContext(Dispatchers.IO) {
                    CardImages.load(base.applicationContext, cell.data, maxOf(size.width, size.height))
                }
                if (bmp != null) image.setImageBitmap(bmp)
            }
        }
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
        names.setOnClickListener { if (!actions.hasNotificationAccess()) actions.openNotificationAccess() }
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
        lastWeather = now
        val box = weatherBox ?: return
        later(box) { drawWeather(box, now) }
    }

    private fun drawWeather(box: LinearLayout, now: WeatherNow?) {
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
        later(list) { drawNotices(list) }
    }

    private fun drawNotices(list: LinearLayout) {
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
        if (frameless) {
            // Bóng nhẹ ngược màu để chữ không chìm vào ảnh nền
            val shade = if (Glass.isNight(ctx)) Color.argb(120, 0, 0, 0) else Color.argb(130, 255, 255, 255)
            setShadowLayer(5f * density, 0f, density, shade)
        }
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    companion object {
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        private val CARS = listOf("blue", "red", "white", "gray")

        private const val DEFAULT =
            "clock,1,1,18,9,0,a,120,;speed,20,1,9,9,0,a,120,;weather,31,1,16,8,0,a,100,;" +
                "car,3,10,27,13,0,a,100,blue;music,1,24,17,8,0,a,90,;tpms,31,19,16,13,0,a,90,"

        /** Giờ, ngày và Wi-Fi đã có chỗ cố định trên dock nên cột không lặp lại đồng hồ. */
        private const val COLUMN_DEFAULT =
            "weather,0,1,24,10,0,a,90,;speed,0,13,24,11,0,a,100,;music,0,28,24,17,0,a,100,"
        private const val COLUMN_DEFAULT_TPMS =
            "weather,0,0,24,9,0,a,90,;speed,0,10,24,10,0,a,90,;music,0,21,24,13,0,a,90,;tpms,0,35,24,13,0,a,90,"

        private fun source(prefs: LauncherPrefs, zone: Zone): String =
            if (zone == Zone.SCREEN) prefs.dashLayout.ifBlank { DEFAULT }
            else prefs.columnLayout.ifBlank { if (prefs.tpmsInColumn) COLUMN_DEFAULT_TPMS else COLUMN_DEFAULT }

        private fun load(prefs: LauncherPrefs, zone: Zone): List<Cell> {
            val out = ArrayList<Cell>()
            for (part in source(prefs, zone).split(";")) {
                val p = part.split(",")
                val n = p.drop(1).take(4).mapNotNull { it.toIntOrNull() }
                if (n.size != 4) continue
                if (p.size == 5) {
                    // Bố cục của bản 1.7 dùng lưới 12x8, và đồng hồ gộp chung với tốc độ
                    val cell = Cell(p[0], n[0] * 4, n[1] * 4, n[2] * 4, n[3] * 4)
                    if (cell.key == Card.CLOCK.id && cell.w >= 14) {
                        out.add(Cell(Card.SPEED.id, cell.x + cell.w - 5, cell.y, 5, cell.h, scale = 70))
                        cell.w -= 5
                        cell.scale = 80
                    }
                    out.add(cell)
                } else if (p.size >= 9) {
                    val data = runCatching { URLDecoder.decode(p[8], "UTF-8") }.getOrDefault("")
                    out.add(Cell(p[0], n[0], n[1], n[2], n[3], p[5] == "1", p[6], p[7].toIntOrNull() ?: 100, data))
                }
            }
            return out
        }

        fun has(prefs: LauncherPrefs, zone: Zone, card: Card): Boolean = load(prefs, zone).any { it.key == card.id }

        fun hasWidgets(prefs: LauncherPrefs): Boolean =
            Zone.values().any { zone -> load(prefs, zone).any { it.widgetId != null } }

        /** Tên các thẻ đang đặt, để hiện trong mục bố cục. */
        fun summary(prefs: LauncherPrefs, zone: Zone): String = load(prefs, zone).joinToString(", ") { cell ->
            when (cell.key) {
                "car", "image" -> "Ảnh"
                "text" -> "Dòng chữ"
                "app" -> "Lối tắt"
                else -> Card.values().firstOrNull { it.id == cell.key }?.label ?: "Widget"
            }
        }.ifEmpty { "Chưa có thẻ" }
    }
}
