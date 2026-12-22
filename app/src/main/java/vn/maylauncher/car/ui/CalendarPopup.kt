package vn.maylauncher.car.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import vn.maylauncher.car.R
import vn.maylauncher.car.core.LunarCalendarUtil
import vn.maylauncher.car.ui.glass.Glass
import vn.maylauncher.car.ui.glass.GlassStyle
import java.util.Calendar

/** Lịch hiện ngay tại chỗ đồng hồ vừa bấm. */
class CalendarPopup(private val container: FrameLayout) {

    private val ctx = container.context
    private val density = ctx.resources.displayMetrics.density

    val isOpen: Boolean get() = container.visibility == View.VISIBLE

    fun open(anchor: View) {
        val content = CalendarContent(ctx, dp(364))
        val root = content.view
        root.background = Glass.surface(root, GlassStyle.PANEL, 26f)
        root.setPadding(dp(16), dp(14), dp(16), dp(14))
        root.isClickable = true

        val at = IntArray(2)
        anchor.getLocationInWindow(at)
        val screen = container.rootView
        val width = dp(430)
        val height = dp(364 + 46 + 34 + 28)
        val margin = dp(8)
        val lp = FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.leftMargin = at[0].coerceIn(margin, maxOf(margin, screen.width - width - margin))
        lp.topMargin = (at[1] + anchor.height + margin).coerceIn(margin, maxOf(margin, screen.height - height - margin))

        container.removeAllViews()
        container.addView(root, lp)
        container.setOnClickListener { close() }
        container.visibility = View.VISIBLE
        content.goToday()
        root.pivotX = 0f
        root.pivotY = 0f
        root.scaleX = 0.92f
        root.scaleY = 0.92f
        root.alpha = 0f
        root.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(150L).withLayer().start()
    }

    fun close() {
        container.visibility = View.GONE
        container.removeAllViews()
    }

    private fun dp(value: Int): Int = (value * density).toInt()
}

/**
 * Nội dung lịch tháng kèm âm lịch, dùng cho cả bảng nổi và thẻ trên màn phụ.
 * [gridHeight] null: phần lưới tự giãn theo chỗ trống.
 */
class CalendarContent(private val ctx: Context, gridHeight: Int?) {

    private val density = ctx.resources.displayMetrics.density
    private var year = 0
    private var month = 0 // 0..11
    private val title: TextView = text(18f, R.color.text_primary, true)
    private val footer: TextView = text(14f, R.color.text_secondary, false)
    private val grid = MonthView(ctx) { d, m, y -> showLunar(d, m, y) }

    val view: LinearLayout = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    init {
        val header = LinearLayout(ctx)
        header.gravity = Gravity.CENTER_VERTICAL
        header.addView(arrow(R.drawable.ic_chevron_left, "Tháng trước") { move(-1) }, square())
        title.gravity = Gravity.CENTER
        title.setOnClickListener { goToday() }
        header.addView(title, LinearLayout.LayoutParams(0, dp(46), 1f))
        header.addView(arrow(R.drawable.ic_chevron_right, "Tháng sau") { move(1) }, square())
        view.addView(header)
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        view.addView(
            grid,
            if (gridHeight != null) LinearLayout.LayoutParams(match, gridHeight)
            else LinearLayout.LayoutParams(match, 0, 1f)
        )
        footer.gravity = Gravity.CENTER
        footer.maxLines = 1
        view.addView(footer, LinearLayout.LayoutParams(match, dp(34)))
    }

    fun goToday() {
        val now = Calendar.getInstance()
        year = now.get(Calendar.YEAR)
        month = now.get(Calendar.MONTH)
        val day = now.get(Calendar.DAY_OF_MONTH)
        render()
        grid.select(day, month + 1, year)
        showLunar(day, month + 1, year)
    }

    private fun move(delta: Int) {
        val index = year * 12 + month + delta
        year = index / 12
        month = index % 12
        render()
    }

    private fun render() {
        title.text = "Tháng ${month + 1}, $year"
        grid.show(year, month)
    }

    private fun showLunar(day: Int, month: Int, year: Int) {
        val l = LunarCalendarUtil.solarToLunar(day, month, year)
        val leap = if (l.isLeap) " nhuận" else ""
        footer.text = "Âm lịch: ngày ${l.day} tháng ${l.month}$leap năm ${canChi(l.year)}"
    }

    private fun canChi(y: Int): String = CAN[(y + 6) % 10] + " " + CHI[(y + 8) % 12]

    private fun arrow(icon: Int, label: String, onClick: () -> Unit) = ImageButton(ctx).apply {
        setImageResource(icon)
        background = Glass.button(ctx, radiusDp = 16f)
        contentDescription = label
        setOnClickListener { onClick() }
    }

    private fun square() = LinearLayout.LayoutParams(dp(50), dp(46))

    private fun text(sp: Float, color: Int, bold: Boolean) = TextView(ctx).apply {
        textSize = sp
        setTextColor(ContextCompat.getColor(ctx, color))
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    private companion object {
        val CAN = arrayOf("Giáp", "Ất", "Bính", "Đinh", "Mậu", "Kỷ", "Canh", "Tân", "Nhâm", "Quý")
        val CHI = arrayOf("Tý", "Sửu", "Dần", "Mão", "Thìn", "Tỵ", "Ngọ", "Mùi", "Thân", "Dậu", "Tuất", "Hợi")
    }
}

/** Vẽ cả tháng trong một view: nhẹ hơn nhiều so với 42 ô TextView. */
@SuppressLint("ViewConstructor")
private class MonthView(
    context: Context,
    private val onPick: (Int, Int, Int) -> Unit
) : View(context) {

    private class Cell(
        val day: Int, val month: Int, val year: Int, val lunar: String, val special: Boolean, val inMonth: Boolean
    )

    private val d = resources.displayMetrics.density
    private val primary = ContextCompat.getColor(context, R.color.text_primary)
    private val secondary = ContextCompat.getColor(context, R.color.text_secondary)
    private val accent = ContextCompat.getColor(context, R.color.accent_cyan)
    private val red = ContextCompat.getColor(context, R.color.accent_red)
    private val selectedFill = ContextCompat.getColor(context, R.color.tile_on)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private var cells: List<Cell> = emptyList()
    private var selected = 0
    private val today = Calendar.getInstance().let {
        key(it.get(Calendar.DAY_OF_MONTH), it.get(Calendar.MONTH) + 1, it.get(Calendar.YEAR))
    }

    fun show(year: Int, month: Int) {
        val cal = Calendar.getInstance()
        cal.clear()
        cal.set(year, month, 1, 12, 0)
        val lead = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7 // tuần bắt đầu từ thứ hai
        cal.add(Calendar.DAY_OF_MONTH, -lead)
        cells = List(42) {
            val day = cal.get(Calendar.DAY_OF_MONTH)
            val m = cal.get(Calendar.MONTH)
            val y = cal.get(Calendar.YEAR)
            val l = LunarCalendarUtil.solarToLunar(day, m + 1, y)
            cal.add(Calendar.DAY_OF_MONTH, 1)
            Cell(
                day, m + 1, y,
                if (l.day == 1) "${l.day}/${l.month}" else l.day.toString(),
                l.day == 1 || l.day == 15, m == month
            )
        }
        invalidate()
    }

    fun select(day: Int, month: Int, year: Int) {
        selected = key(day, month, year)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val cw = width / 7f
        val head = HEAD * d
        val ch = (height - head) / 6f
        paint.typeface = medium
        paint.textSize = 13f * d
        for (i in 0 until 7) {
            paint.color = if (i == 6) red else secondary
            canvas.drawText(WEEK[i], cw * (i + 0.5f), head * 0.68f, paint)
        }
        cells.forEachIndexed { i, cell ->
            val cx = cw * (i % 7 + 0.5f)
            val top = head + ch * (i / 7)
            val k = key(cell.day, cell.month, cell.year)
            val isToday = k == today
            if (isToday || k == selected) {
                paint.color = if (isToday) accent else selectedFill
                val half = minOf(cw, ch) / 2f - d
                canvas.drawRoundRect(cx - half, top + ch / 2 - half, cx + half, top + ch / 2 + half, 13f * d, 13f * d, paint)
            }
            val alpha = if (cell.inMonth) 255 else 90
            paint.typeface = medium
            paint.textSize = minOf(18f * d, ch * 0.36f)
            paint.color = if (isToday) Color.WHITE else if (i % 7 == 6) red else primary
            paint.alpha = alpha
            canvas.drawText(cell.day.toString(), cx, top + ch * 0.50f, paint)
            paint.typeface = Typeface.DEFAULT
            paint.textSize = minOf(11f * d, ch * 0.23f)
            paint.color = if (isToday) Color.WHITE else if (cell.special) red else secondary
            paint.alpha = alpha
            canvas.drawText(cell.lunar, cx, top + ch * 0.79f, paint)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val head = HEAD * d
            val col = (event.x / (width / 7f)).toInt().coerceIn(0, 6)
            val row = ((event.y - head) / ((height - head) / 6f)).toInt()
            val cell = if (event.y >= head) cells.getOrNull(row * 7 + col) else null
            if (cell != null) {
                select(cell.day, cell.month, cell.year)
                onPick(cell.day, cell.month, cell.year)
            }
        }
        return true
    }

    private fun key(day: Int, month: Int, year: Int): Int = year * 10000 + month * 100 + day

    private companion object {
        const val HEAD = 32f
        val WEEK = arrayOf("T2", "T3", "T4", "T5", "T6", "T7", "CN")
    }
}
