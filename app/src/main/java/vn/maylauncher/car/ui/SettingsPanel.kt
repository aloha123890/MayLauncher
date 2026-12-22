package vn.maylauncher.car.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.GridLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import vn.maylauncher.car.R
import vn.maylauncher.car.core.LauncherPrefs
import vn.maylauncher.car.core.PerfMode
import vn.maylauncher.car.ui.glass.Glass
import vn.maylauncher.car.ui.glass.GlassStyle
import vn.maylauncher.car.ui.glass.Wallpapers

/**
 * Mục cài đặt riêng của launcher. Phủ lên màn chính nên app trong khung PiP vẫn chạy.
 * Dựng khi mở, gỡ hẳn khi đóng để không chiếm RAM.
 *
 * Thêm mục mới: viết một hàm trong nhóm "Các trang" rồi khai báo vào [pages].
 */
class SettingsPanel(
    private val container: FrameLayout,
    private val prefs: LauncherPrefs,
    private val actions: Actions
) {
    interface Actions {
        fun onAppearanceChanged()
        fun onThemeChanged()
        fun pickWallpaperImage()
        fun onDashboardChanged()
        fun chooseWeatherPlace()
        fun arrangeDashboard()
        fun arrangeColumn()
        fun onDockMoved()
        fun isForceResizeOn(): Boolean?
        fun setForceResize(on: Boolean)
        fun tpmsReport(): String
        fun loadWallpaperThumb(id: String, onReady: (Bitmap) -> Unit)
        fun onPerformanceChanged()
        fun onPipPrefsChanged()
        fun openPipLayout()
        fun pickDockApp(target: DockTarget)
        fun dockAppLabel(target: DockTarget): String
        fun performanceReport(): String
        fun freeMemory()
        fun systemReport(): String
        fun checkOta(onStatus: (String) -> Unit)
        fun openDefaultLauncherSettings()
        fun openNotificationAccess()
        fun openAndroidSettings()
    }

    enum class DockTarget(val label: String) { MAP("Nút Bản đồ"), MUSIC("Nút Nhạc"), CAR("Nút Xe") }

    private class Page(val title: String, val build: (LinearLayout) -> Unit)

    private val ctx: Context = container.context
    private val density = ctx.resources.displayMetrics.density
    private var pageIndex = 0
    private var tabs: List<TextView> = emptyList()
    private var content: LinearLayout? = null
    private var scroll: ScrollView? = null

    private val pages = listOf(
        Page("Giao diện") { appearance(it) },
        Page("Khung") { pip(it) },
        Page("Tiện ích") { screen(it) },
        Page("Hiệu năng") { performance(it) },
        Page("Nút trên Dock") { dock(it) },
        Page("Hệ thống") { system(it) }
    )

    val isOpen: Boolean get() = container.visibility == View.VISIBLE

    fun openAppearance() {
        pageIndex = 0
        open()
    }

    fun open() {
        container.removeAllViews()
        container.addView(buildShell(), FrameLayout.LayoutParams(MATCH, MATCH))
        container.visibility = View.VISIBLE
        showPage(pageIndex)
    }

    fun close() {
        container.visibility = View.GONE
        container.removeAllViews()
        tabs = emptyList()
        content = null
        scroll = null
    }

    /** Dựng lại trang đang xem, dùng khi dữ liệu bên ngoài vừa đổi. */
    fun refresh() {
        if (isOpen) showPage(pageIndex)
    }

    // ---------------------------------------------------------------- Các trang

    private fun appearance(p: LinearLayout) {
        wallpapers(p)
        choice(p, "Tông màu", null, listOf(true to "Sáng", false to "Tối"), { prefs.lightTheme }) {
            if (prefs.lightTheme != it) {
                prefs.lightTheme = it
                actions.onThemeChanged()
            }
        }
        choice(p, "Độ đậm của kính", null, Glass.depthOptions, { prefs.glassDepth }) {
            prefs.glassDepth = it
            actions.onAppearanceChanged()
        }
        choice(p, "Vị trí thanh dock", null, listOf(false to "Bên trái", true to "Phía dưới"), { prefs.dockAtBottom }) {
            prefs.dockAtBottom = it
            actions.onDockMoved()
        }
        choice(
            p, "Giờ, ngày và Wi-Fi", null,
            listOf("dock" to "Trên dock", "top" to "Thanh trên cùng", "off" to "Ẩn"), { prefs.statusPlace }
        ) {
            prefs.statusPlace = it
            actions.onDockMoved()
        }
        toggle(p, "Đồng hồ 24 giờ", null, prefs.use24Hour) {
            prefs.use24Hour = it
            actions.onAppearanceChanged()
        }
    }

    private fun wallpapers(p: LinearLayout) {
        val box = card(p, horizontal = false)
        box.addView(labels("Hình nền", null))
        val grid = GridLayout(ctx).apply { columnCount = 4 }
        val tiles = ArrayList<Pair<String, View>>()
        fun mark() = tiles.forEach { (id, view) ->
            view.foreground = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                if (id == prefs.wallpaperId) {
                    setStroke(dp(4), ContextCompat.getColor(ctx, R.color.accent_cyan))
                }
            }
        }
        fun addTile(view: View) {
            val lp = GridLayout.LayoutParams(
                GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f)
            )
            lp.width = 0
            lp.height = dp(104)
            lp.setMargins(0, dp(12), dp(12), 0)
            grid.addView(view, lp)
        }
        val ids = Wallpapers.builtIn.map { it.id to it.label } +
            if (Wallpapers.hasCustom(ctx)) listOf(Wallpapers.CUSTOM to "Ảnh của bạn") else emptyList()
        for ((id, label) in ids) {
            val image = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = GradientDrawable().apply {
                    setColor(ContextCompat.getColor(ctx, R.color.track))
                    cornerRadius = dp(18).toFloat()
                }
                clipToOutline = true
                contentDescription = label
                setOnClickListener {
                    prefs.wallpaperId = id
                    mark()
                    actions.onAppearanceChanged()
                }
            }
            actions.loadWallpaperThumb(id) { image.setImageBitmap(it) }
            tiles.add(id to image)
            addTile(image)
        }
        val pick = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER
            setImageResource(R.drawable.ic_image)
            background = Glass.button(ctx, radiusDp = 18f)
            contentDescription = "Chọn ảnh từ máy"
            setOnClickListener { actions.pickWallpaperImage() }
        }
        addTile(pick)
        mark()
        box.addView(grid, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    private fun pip(p: LinearLayout) {
        action(p, "Bố cục và ứng dụng", null, "Mở") {
            actions.openPipLayout()
        }
        toggle(
            p, "Khoá xoay trong khung", null,
            prefs.lockPipOrientation
        ) {
            prefs.lockPipOrientation = it
            actions.onPipPrefsChanged()
        }
        toggle(p, "Tự thu nhỏ nội dung khi khung hẹp", null, prefs.autoFitDpi) {
            prefs.autoFitDpi = it
            actions.onPipPrefsChanged()
        }
        actions.isForceResizeOn()?.let { on ->
            toggle(p, "Ép mọi ứng dụng co giãn theo khung", "Cần khởi động lại máy để có hiệu lực", on) {
                actions.setForceResize(it)
            }
        }
        toggle(p, "Mở lại ứng dụng khi khởi động", null, prefs.autoRestorePip) {
            prefs.autoRestorePip = it
        }
    }

    private fun screen(p: LinearLayout) {
        action(p, "Cột tiện ích cạnh khung app", "Đổi thẻ, đổi cỡ, kéo tự do", "Mở") { actions.arrangeColumn() }
        action(p, "Sắp xếp màn phụ", "Thẻ, widget, ảnh xe, dòng chữ", "Mở") { actions.arrangeDashboard() }
        action(p, "Nơi xem thời tiết", prefs.weatherPlace.substringAfterLast(";").ifBlank { "Theo vị trí xe" }, "Đổi") {
            actions.chooseWeatherPlace()
        }
        choice(p, "Đơn vị áp suất", null, listOf("bar" to "bar", "psi" to "psi", "kPa" to "kPa"), { prefs.tpmsUnit }) {
            prefs.tpmsUnit = it
            actions.onDashboardChanged()
        }
        val tpms = note(p, actions.tpmsReport())
        tpms.setOnClickListener { tpms.text = actions.tpmsReport() }
    }

    private fun performance(p: LinearLayout) {
        val report = note(p, actions.performanceReport())
        val refresh = {
            actions.onPerformanceChanged()
            report.text = actions.performanceReport()
        }
        choice(
            p, "Chế độ", null,
            PerfMode.values().map { it to it.label }, { prefs.perfMode }
        ) {
            prefs.perfMode = it
            refresh()
        }
        choice(
            p, "Độ nét khung", null,
            listOf(0 to "Theo chế độ", 60 to "60%", 75 to "75%", 85 to "85%", 100 to "100%"),
            { prefs.renderScalePercent }
        ) {
            prefs.renderScalePercent = it
            refresh()
        }
        toggle(
            p, "Tạm dừng khung khi mở app khác", "Nhẹ máy hơn, nhưng nhạc trong khung sẽ ngừng",
            prefs.suspendWhenHidden
        ) {
            prefs.suspendWhenHidden = it
            actions.onPipPrefsChanged()
        }
        action(p, "Dọn bộ nhớ tạm", null, "Dọn") {
            actions.freeMemory()
            report.text = actions.performanceReport()
        }
    }

    private fun dock(p: LinearLayout) {
        for (target in DockTarget.values()) {
            action(p, target.label, actions.dockAppLabel(target), "Đổi") { actions.pickDockApp(target) }
        }
    }

    private fun system(p: LinearLayout) {
        val ota = note(p, "Chưa kiểm tra cập nhật.")
        action(p, "Cập nhật", null, "Kiểm tra") {
            actions.checkOta { ota.text = it }
        }
        action(p, "Đặt làm màn hình chính", null, "Mở") { actions.openDefaultLauncherSettings() }
        action(p, "Quyền đọc nhạc đang phát", null, "Mở") { actions.openNotificationAccess() }
        action(p, "Cài đặt Android", null, "Mở") { actions.openAndroidSettings() }
        note(p, actions.systemReport()).typeface = Typeface.MONOSPACE
    }

    // ---------------------------------------------------------------- Khung

    private fun buildShell(): View {
        val row = LinearLayout(ctx)
        row.background = Glass.surface(row, GlassStyle.PANEL, 28f)
        row.setPadding(dp(18), dp(18), dp(18), dp(18))
        val nav = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        nav.addView(text("Cài đặt", 24f, R.color.text_primary, bold = true).apply {
            setPadding(dp(14), dp(4), 0, dp(16))
        })
        tabs = pages.mapIndexed { i, page ->
            text(page.title, 16f, R.color.text_primary, bold = true).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), 0, dp(12), 0)
                setOnClickListener { showPage(i) }
            }
        }
        tabs.forEach { nav.addView(it, LinearLayout.LayoutParams(MATCH, dp(54)).apply { bottomMargin = dp(8) }) }
        val navScroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            addView(nav)
        }
        row.addView(navScroll, LinearLayout.LayoutParams(dp(210), MATCH))

        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, dp(6), dp(12))
        }
        content = body
        val bodyScroll = ScrollView(ctx).apply { addView(body) }
        scroll = bodyScroll
        row.addView(bodyScroll, LinearLayout.LayoutParams(0, MATCH, 1f).apply { marginStart = dp(18) })

        val closeButton = ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_close)
            background = Glass.button(ctx, radiusDp = 26f)
            contentDescription = "Đóng cài đặt"
            setOnClickListener { close() }
        }
        row.addView(closeButton, LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginStart = dp(12) })
        return row
    }

    private fun showPage(index: Int) {
        pageIndex = index
        tabs.forEachIndexed { i, tab ->
            tab.background = Glass.button(ctx, active = i == index, radiusDp = 18f)
            tab.setTextColor(textOn(i == index))
        }
        val body = content ?: return
        body.removeAllViews()
        pages[index].build(body)
        scroll?.scrollTo(0, 0)
    }

    // ---------------------------------------------------------------- Thành phần dùng lại

    private fun card(parent: LinearLayout, horizontal: Boolean): LinearLayout {
        val view = LinearLayout(ctx).apply {
            orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            if (horizontal) gravity = Gravity.CENTER_VERTICAL
            background = Glass.plain(ctx, GlassStyle.BUTTON, 20f)
            setPadding(dp(18), dp(14), dp(18), dp(14))
        }
        parent.addView(view, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) })
        return view
    }

    private fun labels(title: String, hint: String?): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(title, 16f, R.color.text_primary, bold = true))
            if (hint != null) {
                addView(text(hint, 13f, R.color.text_secondary).apply { setPadding(0, dp(3), 0, 0) })
            }
        }

    private fun toggle(parent: LinearLayout, title: String, hint: String?, value: Boolean, onChange: (Boolean) -> Unit) {
        val row = card(parent, horizontal = true)
        row.addView(labels(title, hint), LinearLayout.LayoutParams(0, WRAP, 1f))
        val switch = SwitchCompat(ctx).apply {
            isChecked = value
            contentDescription = title
            setOnCheckedChangeListener { _, checked -> onChange(checked) }
        }
        row.addView(switch, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(12) })
        row.setOnClickListener { switch.toggle() }
    }

    private fun action(parent: LinearLayout, title: String, hint: String?, button: String, onClick: () -> Unit) {
        val row = card(parent, horizontal = true)
        row.addView(labels(title, hint), LinearLayout.LayoutParams(0, WRAP, 1f))
        row.addView(chip(button, false) { onClick() }, chipParams().apply { marginStart = dp(12) })
    }

    private fun <T> choice(
        parent: LinearLayout,
        title: String,
        hint: String?,
        options: List<Pair<T, String>>,
        current: () -> T,
        onPick: (T) -> Unit
    ) {
        val box = card(parent, horizontal = false)
        box.addView(labels(title, hint))
        val row = LinearLayout(ctx)
        val chips = ArrayList<TextView>()
        fun paint() {
            val now = current()
            options.forEachIndexed { i, option ->
                chips[i].background = Glass.button(ctx, active = option.first == now, radiusDp = 23f)
                chips[i].setTextColor(textOn(option.first == now))
            }
        }
        for (option in options) {
            val view = chip(option.second, false) {
                onPick(option.first)
                paint()
            }
            chips.add(view)
            row.addView(view, chipParams().apply { marginEnd = dp(10) })
        }
        paint()
        val scroller = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
        box.addView(scroller, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12) })
    }

    private fun note(parent: LinearLayout, value: String): TextView {
        val box = card(parent, horizontal = false)
        val view = text(value, 14f, R.color.text_secondary)
        view.setLineSpacing(dp(3).toFloat(), 1f)
        box.addView(view)
        return view
    }

    private fun chip(label: String, active: Boolean, onClick: () -> Unit): TextView =
        text(label, 15f, R.color.text_primary, bold = true).apply {
            gravity = Gravity.CENTER
            minWidth = dp(76)
            setPadding(dp(18), 0, dp(18), 0)
            background = Glass.button(ctx, active, 23f)
            setOnClickListener { onClick() }
        }

    private fun textOn(active: Boolean): Int =
        if (active) Color.WHITE else ContextCompat.getColor(ctx, R.color.text_primary)

    private fun chipParams() = LinearLayout.LayoutParams(WRAP, dp(46))

    private fun text(value: String, sp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(ctx).apply {
            text = value
            textSize = sp
            setTextColor(ContextCompat.getColor(ctx, color))
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }

    private fun dp(value: Int): Int = (value * density).toInt()

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
