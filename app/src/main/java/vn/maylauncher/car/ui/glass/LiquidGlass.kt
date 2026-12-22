package vn.maylauncher.car.ui.glass

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import kotlin.math.max
import kotlin.math.min

/** Loại bề mặt kính. PANEL gần như đục để chữ dễ đọc khi phủ lên video. */
enum class GlassStyle { CARD, DOCK, BUTTON, ACTIVE, PANEL }

/**
 * Kính lỏng không dùng blur thời gian thực (blur rất nặng trên GPU đời thấp, và Android 9 không có
 * RenderEffect). Hiệu ứng gồm: nền chuyển sắc trong mờ, vệt sáng góc trên, viền khúc xạ sáng-tối-sáng.
 * Shader chỉ dựng lại khi đổi kích thước.
 */
class LiquidGlassDrawable(
    private val radius: Float,
    private val hairline: Float,
    private val style: GlassStyle
) : Drawable() {

    private val rect = RectF()
    private val rimRect = RectF()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeWidth = hairline
    }

    override fun onBoundsChange(bounds: Rect) {
        rect.set(bounds)
        rimRect.set(rect)
        rimRect.inset(hairline / 2f, hairline / 2f)
        buildShaders()
    }

    private fun buildShaders() {
        val w = rect.width()
        val h = rect.height()
        if (w <= 0f || h <= 0f) return
        val depth = Glass.depth
        val top: Int
        val bottom: Int
        when (style) {
            GlassStyle.CARD -> { top = argb(depth, 0x3A4C68); bottom = argb(depth + 0.10f, 0x111A2B) }
            GlassStyle.DOCK -> { top = argb(depth, 0x42536F); bottom = argb(depth + 0.12f, 0x121B2C) }
            GlassStyle.BUTTON -> { top = argb(0.20f, 0xFFFFFF); bottom = argb(0.08f, 0xFFFFFF) }
            GlassStyle.ACTIVE -> { top = argb(0.58f, 0x7DD3FC); bottom = argb(0.34f, 0x2F7FE0) }
            GlassStyle.PANEL -> { top = argb(0.97f, 0x24324A); bottom = argb(0.98f, 0x0D1524) }
        }
        fill.shader = LinearGradient(0f, rect.top, 0f, rect.bottom, top, bottom, Shader.TileMode.CLAMP)

        if (Glass.rich) {
            val r = max(1f, min(max(w, h) * 0.75f, min(w, h) * 1.6f))
            val a = if (style == GlassStyle.PANEL) 0.08f else 0.20f
            shine.shader = RadialGradient(
                rect.left + w * 0.18f, rect.top, r,
                argb(a, 0xFFFFFF), argb(0f, 0xFFFFFF), Shader.TileMode.CLAMP
            )
            rim.shader = LinearGradient(
                rect.left, rect.top, rect.right, rect.bottom,
                intArrayOf(argb(0.78f, 0xFFFFFF), argb(0.16f, 0xFFFFFF), argb(0.07f, 0xFFFFFF), argb(0.42f, 0xBFE3FF)),
                floatArrayOf(0f, 0.32f, 0.68f, 1f), Shader.TileMode.CLAMP
            )
        } else {
            rim.shader = null
            rim.color = argb(0.22f, 0xFFFFFF)
        }
    }

    override fun draw(canvas: Canvas) {
        canvas.drawRoundRect(rect, radius, radius, fill)
        if (Glass.rich) canvas.drawRoundRect(rect, radius, radius, shine)
        canvas.drawRoundRect(rimRect, radius, radius, rim)
    }

    override fun getOutline(outline: Outline) {
        outline.setRoundRect(bounds, radius)
        outline.alpha = 0f // không đổ bóng, chỉ dùng để bo góc
    }

    override fun setAlpha(alpha: Int) {
        fill.alpha = alpha
        shine.alpha = alpha
        rim.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fill.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private fun argb(alpha: Float, rgb: Int): Int =
        ((alpha.coerceIn(0f, 1f) * 255f).toInt() shl 24) or (rgb and 0xFFFFFF)
}

object Glass {
    /** Bật vệt sáng và viền khúc xạ; tắt ở chế độ Tiết kiệm. */
    var rich = true
    /** Độ đậm của kính, 0.30 (trong) .. 0.72 (đậm). */
    var depth = 0.48f

    val depthOptions = listOf(30 to "Trong", 48 to "Vừa", 72 to "Đậm")

    fun surface(context: Context, style: GlassStyle, radiusDp: Float): Drawable {
        val d = context.resources.displayMetrics.density
        return LiquidGlassDrawable(radiusDp * d, max(1f, 1.2f * d), style)
    }

    fun button(context: Context, active: Boolean = false, radiusDp: Float = 20f): Drawable =
        RippleDrawable(
            ColorStateList.valueOf(Color.argb(90, 255, 255, 255)),
            surface(context, if (active) GlassStyle.ACTIVE else GlassStyle.BUTTON, radiusDp),
            null
        )
}

/** Hình nền vẽ bằng code: không tốn dung lượng APK, chỉ giữ một bitmap nhỏ trong RAM. */
enum class GlassWallpaper(
    val id: String,
    val label: String,
    private val top: Int,
    private val bottom: Int,
    private val glowA: Int,
    private val glowB: Int,
    private val glowC: Int
) {
    OCEAN("ocean", "Đại dương", 0x0A1730, 0x06101F, 0x1D8FE8, 0x18B9B0, 0x4B5BE6),
    AURORA("aurora", "Cực quang", 0x081C24, 0x07121C, 0x17B67F, 0x2C7FE0, 0x7C5CE8),
    SUNSET("sunset", "Hoàng hôn", 0x2A1430, 0x120B1E, 0xF0713A, 0xD63A7E, 0x5A3FD0),
    GRAPHITE("graphite", "Than chì", 0x1C222B, 0x0B0E13, 0x55657C, 0x3A4656, 0x6C7A8E);

    fun render(screenW: Int, screenH: Int): Bitmap {
        val w = max(2, screenW / DOWNSCALE)
        val h = max(2, screenH / DOWNSCALE)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val wf = w.toFloat()
        val hf = h.toFloat()
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, hf, opaque(top), opaque(bottom), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, wf, hf, p)

        fun glow(cx: Float, cy: Float, r: Float, rgb: Int, alpha: Int) {
            p.shader = RadialGradient(
                cx * wf, cy * hf, r * wf,
                (alpha shl 24) or rgb, rgb, Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, wf, hf, p)
        }
        glow(0.12f, 0.10f, 0.55f, glowA, 0xB0)
        glow(0.92f, 0.22f, 0.45f, glowC, 0x98)
        glow(0.62f, 1.02f, 0.55f, glowB, 0xA0)

        // Dải lụa sáng để kính có thứ mà "khúc xạ"
        val ribbon = Path()
        for (i in 0..2) {
            val y = hf * (0.30f + i * 0.20f)
            ribbon.reset()
            ribbon.moveTo(0f, y)
            ribbon.cubicTo(wf * 0.30f, y - hf * 0.34f, wf * 0.62f, y + hf * 0.36f, wf, y - hf * 0.10f)
            ribbon.lineTo(wf, y + hf * 0.05f)
            ribbon.cubicTo(wf * 0.62f, y + hf * 0.56f, wf * 0.30f, y - hf * 0.10f, 0f, y + hf * 0.16f)
            ribbon.close()
            p.shader = LinearGradient(
                0f, 0f, wf, hf, 0x1EFFFFFF, 0x04FFFFFF, Shader.TileMode.CLAMP
            )
            c.drawPath(ribbon, p)
        }
        return bmp
    }

    private fun opaque(rgb: Int): Int = (0xFF shl 24) or rgb

    companion object {
        private const val DOWNSCALE = 3
        fun fromId(id: String?): GlassWallpaper = values().firstOrNull { it.id == id } ?: OCEAN
    }
}
