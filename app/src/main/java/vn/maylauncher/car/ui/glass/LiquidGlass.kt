package vn.maylauncher.car.ui.glass

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import kotlin.math.max
import kotlin.math.min

/** Loại bề mặt kính. PANEL gần như đục để chữ dễ đọc khi phủ lên app khác. */
enum class GlassStyle { CARD, DOCK, BUTTON, ACTIVE, PANEL }

/**
 * Kính mờ: lấy đúng vùng ảnh nền đã làm nhoè sẵn nằm sau bề mặt, phủ thêm màu kính, vệt sáng và viền.
 * Ảnh nhoè chỉ tính một lần khi đổi hình nền nên lúc chạy không tốn blur.
 */
class LiquidGlassDrawable(
    private val owner: View?,
    private val radius: Float,
    private val hairline: Float,
    private val style: GlassStyle,
    private val light: Boolean
) : Drawable() {

    private val rect = RectF()
    private val rimRect = RectF()
    private val frost = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frostMatrix = Matrix()
    private val location = IntArray(2)

    init {
        rim.style = Paint.Style.STROKE
        rim.strokeWidth = hairline
    }

    override fun onBoundsChange(bounds: Rect) {
        rect.set(bounds)
        rimRect.set(rect)
        rimRect.inset(hairline / 2f, hairline / 2f)
        val w = rect.width()
        val h = rect.height()
        if (w <= 0f || h <= 0f) return

        val d = Glass.depth
        val colors = when (style) {
            GlassStyle.CARD, GlassStyle.DOCK ->
                if (light) argb(d + 0.14f, 0xFFFFFF) to argb(d, 0xF1F4F9)
                else argb(d, 0x33415A) to argb(d + 0.12f, 0x0E1625)
            GlassStyle.BUTTON ->
                if (light) argb(0.82f, 0xFFFFFF) to argb(0.58f, 0xFFFFFF)
                else argb(0.20f, 0xFFFFFF) to argb(0.09f, 0xFFFFFF)
            GlassStyle.ACTIVE -> argb(1f, 0x3B9BFF) to argb(1f, 0x0A6BE0)
            GlassStyle.PANEL ->
                if (light) argb(0.90f, 0xFFFFFF) to argb(0.86f, 0xEEF2F8)
                else argb(0.90f, 0x202C42) to argb(0.92f, 0x0D1524)
        }
        fill.shader = LinearGradient(
            0f, rect.top, 0f, rect.bottom, colors.first, colors.second, Shader.TileMode.CLAMP
        )
        if (Glass.rich) {
            val r = max(1f, min(max(w, h) * 0.75f, min(w, h) * 1.6f))
            shine.shader = RadialGradient(
                rect.left + w * 0.18f, rect.top, r,
                argb(if (light) 0.34f else 0.16f, 0xFFFFFF), argb(0f, 0xFFFFFF), Shader.TileMode.CLAMP
            )
            val edge = if (light) 0.95f else 0.60f
            rim.shader = LinearGradient(
                rect.left, rect.top, rect.right, rect.bottom,
                intArrayOf(argb(edge, 0xFFFFFF), argb(edge * 0.35f, 0xFFFFFF), argb(edge * 0.2f, 0xFFFFFF), argb(edge * 0.7f, 0xFFFFFF)),
                floatArrayOf(0f, 0.35f, 0.68f, 1f), Shader.TileMode.CLAMP
            )
        } else {
            rim.shader = null
            rim.color = argb(if (light) 0.6f else 0.2f, 0xFFFFFF)
        }
    }

    override fun draw(canvas: Canvas) {
        val shader = Glass.frostShader
        if (owner != null && shader != null) {
            owner.getLocationInWindow(location)
            frostMatrix.setScale(Glass.frostScaleX, Glass.frostScaleY)
            frostMatrix.postTranslate(-location[0].toFloat(), -location[1].toFloat())
            shader.setLocalMatrix(frostMatrix)
            frost.shader = shader
            canvas.drawRoundRect(rect, radius, radius, frost)
        }
        canvas.drawRoundRect(rect, radius, radius, fill)
        if (Glass.rich) canvas.drawRoundRect(rect, radius, radius, shine)
        canvas.drawRoundRect(rimRect, radius, radius, rim)
    }

    override fun getOutline(outline: Outline) {
        outline.setRoundRect(bounds, radius)
        outline.alpha = 0f // không đổ bóng, chỉ dùng để bo góc
    }

    override fun setAlpha(alpha: Int) = Unit

    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private fun argb(alpha: Float, rgb: Int): Int =
        ((alpha.coerceIn(0f, 1f) * 255f).toInt() shl 24) or (rgb and 0xFFFFFF)
}

object Glass {
    var rich = true
    /** Độ đậm của kính, 0.30 (trong) .. 0.75 (đậm). */
    var depth = 0.52f

    private var frostBitmap: Bitmap? = null
    var frostScaleX = 1f
        private set
    var frostScaleY = 1f
        private set

    /** Shader riêng cho mỗi lần vẽ vì mỗi bề mặt nằm ở một vị trí khác nhau. */
    val frostShader: BitmapShader?
        get() = frostBitmap?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }

    val depthOptions = listOf(30 to "Trong", 52 to "Vừa", 75 to "Đậm")

    fun setFrost(bitmap: Bitmap, screenW: Int, screenH: Int) {
        frostBitmap = bitmap
        frostScaleX = screenW / bitmap.width.toFloat()
        frostScaleY = screenH / bitmap.height.toFloat()
    }

    fun isNight(context: Context): Boolean =
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    /** Độ sáng trung bình (0..1) của ảnh nền trong một vùng màn hình, để chọn chữ trắng hay đen. */
    fun brightness(left: Int, top: Int, right: Int, bottom: Int): Float {
        val bmp = frostBitmap ?: return 0.5f
        val x0 = (left / frostScaleX).toInt().coerceIn(0, bmp.width - 1)
        val x1 = (right / frostScaleX).toInt().coerceIn(x0, bmp.width - 1)
        val y0 = (top / frostScaleY).toInt().coerceIn(0, bmp.height - 1)
        val y1 = (bottom / frostScaleY).toInt().coerceIn(y0, bmp.height - 1)
        var sum = 0f
        var count = 0
        for (y in y0..y1 step 2) for (x in x0..x1 step 2) {
            val c = bmp.getPixel(x, y)
            sum += (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)) / 255f
            count++
        }
        return if (count == 0) 0.5f else sum / count
    }

    /** Bề mặt lớn, có nền nhoè phía sau. */
    fun surface(view: View, style: GlassStyle, radiusDp: Float): Drawable =
        create(view.context, view, style, radiusDp)

    /** Nút và ô nhỏ đặt trên một bề mặt kính khác. */
    fun plain(context: Context, style: GlassStyle, radiusDp: Float): Drawable =
        create(context, null, style, radiusDp)

    fun button(context: Context, active: Boolean = false, radiusDp: Float = 20f): Drawable =
        RippleDrawable(
            ColorStateList.valueOf(if (!isNight(context) && !active) Color.argb(40, 0, 0, 0) else Color.argb(80, 255, 255, 255)),
            plain(context, if (active) GlassStyle.ACTIVE else GlassStyle.BUTTON, radiusDp),
            null
        )

    /** Nút màu đặc cho dock: mỗi chức năng một màu để nhận ra nhanh khi đang lái. */
    fun colored(context: Context, top: Int, bottom: Int, radiusDp: Float = 18f): Drawable {
        val d = context.resources.displayMetrics.density
        val body = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, bottom))
        body.cornerRadius = radiusDp * d
        body.setStroke(max(1, d.toInt()), Color.argb(70, 255, 255, 255))
        return RippleDrawable(ColorStateList.valueOf(Color.argb(90, 255, 255, 255)), body, null)
    }

    private fun create(context: Context, owner: View?, style: GlassStyle, radiusDp: Float): Drawable {
        val d = context.resources.displayMetrics.density
        return LiquidGlassDrawable(owner, radiusDp * d, max(1f, 1.2f * d), style, !isNight(context))
    }
}
