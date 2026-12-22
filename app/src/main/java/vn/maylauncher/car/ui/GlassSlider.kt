package vn.maylauncher.car.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import vn.maylauncher.car.R

/** Thanh trượt to, dễ chạm khi ngồi trong xe. */
@SuppressLint("ViewConstructor")
class GlassSlider(
    context: Context,
    private val onChange: (Float) -> Unit
) : View(context) {

    private val d = resources.displayMetrics.density
    private val active = Paint(Paint.ANTI_ALIAS_FLAG)
    private val track = Paint(Paint.ANTI_ALIAS_FLAG)

    var value = 0f
        set(v) {
            val next = v.coerceIn(0f, 1f)
            if (next != field) {
                field = next
                invalidate()
            }
        }

    init {
        active.color = ContextCompat.getColor(context, R.color.accent_cyan)
        track.color = ContextCompat.getColor(context, R.color.track)
    }

    override fun onDraw(canvas: Canvas) {
        val cy = height / 2f
        val bar = 11f * d
        val thumb = 2.5f * d
        val x = thumb + (width - 2 * thumb) * value
        val gap = 6f * d
        if (x + gap < width) canvas.drawRoundRect(x + gap, cy - bar, width.toFloat(), cy + bar, bar, bar, track)
        if (x - gap > 0) canvas.drawRoundRect(0f, cy - bar, x - gap, cy + bar, 8f * d, 8f * d, active)
        canvas.drawRoundRect(x - thumb, cy - 22f * d, x + thumb, cy + 22f * d, thumb, thumb, active)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent.requestDisallowInterceptTouchEvent(true)
                value = event.x / width.coerceAtLeast(1)
                onChange(value)
            }
        }
        return true
    }
}
