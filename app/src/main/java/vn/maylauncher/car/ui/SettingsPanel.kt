package vn.maylauncher.car.ui

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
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
import vn.maylauncher.car.ui.glass.GlassWallpaper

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
        fun onPerformanceChanged()
        fun onPipPrefsChanged()
        fun openPipLayout()
        fun pickDockApp(target: DockTarget)
        fun dockAppLabel(target: DockTarget): String
        fun performanceReport(): String
        fun freeMemory()
        fun systemReport(): String
        fun licenseReport(): String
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
        Page("Khung PiP") { pip(it) },
        Page("Hiệu năng") { performance(it) },
        Page("Nút trên Dock") { dock(it) },
        Page("Hệ thống") { system(it) }
    )

    val isOpen: Boolean get() = container.visibility == View.VISIBLE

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

    // ---------------------------------------------------------------- Các trang

    private fun appearance(p: LinearLayout) {
        choice(
            p, "Hình nền", "Vẽ sẵn một lần, không tốn hiệu năng khi chạy",
            GlassWallpaper.values().map { it.id to it.label }, { prefs.wallpaperId }
        ) {
            prefs.wallpaperId = it
            actions.onAppearanceChanged()
        }
        choice(
            p, "Độ trong của kính", "Chọn Đậm nếu chữ khó đọc khi trời nắng",
            Glass.depthOptions, { prefs.glassDepth }
        ) {
            prefs.glassDepth = it
            actions.onAppearanceChanged()
        }
        toggle(p, "Đồng hồ 24 giờ", null, prefs.use24Hour) {
            prefs.use24Hour = it
            actions.onAppearanceChanged()
        }
    }

    private fun pip(p: LinearLayout) {
        action(p, "Bố cục và ứng dụng từng khung", "1 đến 3 khung, tỷ lệ, DPI, ứng dụng mặc định", "Mở") {
            actions.openPipLayout()
        }
        toggle(
            p, "Khoá xoay trong khung",
            "Từ Android 10. Android 9 không khoá được nhưng hình vẫn giữ thẳng",
            prefs.lockPipOrientation
        ) {
            prefs.lockPipOrientation = it
            actions.onPipPrefsChanged()
        }
        toggle(p, "Mở lại ứng dụng khi khởi động", "Tự chạy lại các ứng dụng đang ở trong khung", prefs.autoRestorePip) {
            prefs.autoRestorePip = it
        }
    }

    private fun performance(p: LinearLayout) {
        val report = note(p, actions.performanceReport())
        val refresh = {
            actions.onPerformanceChanged()
            report.text = actions.performanceReport()
        }
        choice(
            p, "Chế độ", "Tự động chọn theo RAM và số nhân của máy",
            PerfMode.values().map { it to it.label }, { prefs.perfMode }
        ) {
            prefs.perfMode = it
            refresh()
        }
        choice(
            p, "Độ nét khung PiP", "Thấp hơn thì nhẹ GPU hơn, cỡ chữ trong app giữ nguyên",
            listOf(0 to "Theo chế độ", 60 to "60%", 75 to "75%", 85 to "85%", 100 to "100%"),
            { prefs.renderScalePercent }
        ) {
            prefs.renderScalePercent = it
            refresh()
        }
        toggle(
            p, "Ngừng dựng khung khi launcher bị che",
            "Tiết kiệm nhất, nhưng video hoặc nhạc trong khung có thể dừng theo",
            prefs.suspendWhenHidden
        ) { prefs.suspendWhenHidden = it }
        action(p, "Giải phóng bộ nhớ của launcher", "Xoá icon và ảnh tạm đang giữ trong RAM", "Dọn") {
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
        action(p, "Cập nhật launcher", "Kiểm tra và cài bản mới", "Kiểm tra") {
            actions.checkOta { ota.text = it }
        }
        action(p, "Đặt làm màn hình chính", null, "Mở") { actions.openDefaultLauncherSettings() }
        action(p, "Quyền đọc nhạc đang phát", null, "Mở") { actions.openNotificationAccess() }
        action(p, "Cài đặt Android", null, "Mở") { actions.openAndroidSettings() }
        note(p, actions.systemReport()).typeface = Typeface.MONOSPACE
        note(p, actions.licenseReport())
    }

    // ---------------------------------------------------------------- Khung

    private fun buildShell(): View {
        val row = LinearLayout(ctx).apply {
            background = Glass.surface(ctx, GlassStyle.PANEL, 28f)
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }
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
            background = Glass.surface(ctx, GlassStyle.BUTTON, 20f)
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
