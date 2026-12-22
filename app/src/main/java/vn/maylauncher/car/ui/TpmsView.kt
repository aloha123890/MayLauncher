package vn.maylauncher.car.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import androidx.core.content.ContextCompat
import vn.maylauncher.car.R
import vn.maylauncher.car.telemetry.TpmsHub
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/** Áp suất và nhiệt độ bốn bánh quanh hình xe nhìn từ trên xuống. Tự lắng nghe khi đang hiện. */
@SuppressLint("ViewConstructor")
class TpmsView(
    context: Context,
    private val hub: TpmsHub,
    private val unit: () -> String
) : View(context) {

    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val primary = ContextCompat.getColor(context, R.color.text_primary)
    private val secondary = ContextCompat.getColor(context, R.color.text_secondary)
    private val good = ContextCompat.getColor(context, R.color.accent_green)
    private val bad = ContextCompat.getColor(context, R.color.accent_red)
    private val body = ContextCompat.getColor(context, R.color.track)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val listener: () -> Unit = { invalidate() }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        hub.listeners.add(listener)
    }

    override fun onDetachedFromWindow() {
        hub.listeners.remove(listener)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val foot = if (hub.status.isEmpty()) 0f else 24f * d
        val h = height - foot
        val carH = min(h * 0.92f, 230f * d)
        val carW = min(carH * 0.46f, width * 0.26f)
        val top = (h - carH) / 2f
        paint.color = body
        canvas.drawRoundRect(cx - carW / 2, top, cx + carW / 2, top + carH, carW * 0.42f, carW * 0.42f, paint)
        canvas.drawRoundRect(cx - carW * 0.36f, top + carH * 0.24f, cx + carW * 0.36f, top + carH * 0.38f, carW * 0.12f, carW * 0.12f, paint)
        canvas.drawRoundRect(cx - carW * 0.33f, top + carH * 0.74f, cx + carW * 0.33f, top + carH * 0.84f, carW * 0.1f, carW * 0.1f, paint)

        for (i in 0..3) {
            val left = i % 2 == 0
            val y = top + carH * (if (i < 2) 0.24f else 0.76f)
            val tire = hub.tires[i]
            val color = if (tire == null) secondary else if (tire.warning) bad else good
            val x = if (left) cx - carW / 2 - 5f * d else cx + carW / 2 + 5f * d
            paint.color = color
            canvas.drawRoundRect(x - 5f * d, y - carH * 0.095f, x + 5f * d, y + carH * 0.095f, 4f * d, 4f * d, paint)

            val tx = if (left) x - 16f * d else x + 16f * d
            paint.textAlign = if (left) Paint.Align.RIGHT else Paint.Align.LEFT
            paint.typeface = medium
            paint.textSize = 26f * d
            paint.color = if (tire?.warning == true) bad else primary
            canvas.drawText(tire?.let { pressure(it.kpa) } ?: "--", tx, y + 4f * d, paint)
            paint.typeface = Typeface.DEFAULT
            paint.textSize = 13f * d
            paint.color = secondary
            canvas.drawText(tire?.let { "${unitLabel()} · ${it.celsius}°C" } ?: unitLabel(), tx, y + 23f * d, paint)
        }
        if (foot > 0f) {
            paint.textAlign = Paint.Align.CENTER
            paint.color = secondary
            canvas.drawText(hub.status, cx, height - 6f * d, paint)
        }
    }

    private fun unitLabel(): String = unit()

    private fun pressure(kpa: Float): String = when (unit()) {
        "psi" -> (kpa * 0.145038f).roundToInt().toString()
        "kPa" -> kpa.roundToInt().toString()
        else -> String.format(Locale.US, "%.1f", kpa / 100f)
    }
}
