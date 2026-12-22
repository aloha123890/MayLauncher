package vn.maylauncher.car.ui.glass

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import vn.maylauncher.car.R
import java.io.File
import kotlin.math.max

/** Hình nền có sẵn và ảnh người dùng chọn. Mọi hàm nặng đều gọi từ luồng nền. */
object Wallpapers {
    const val CUSTOM = "custom"

    class Item(val id: String, val label: String, val res: Int)

    /** [sharp] để vẽ nền, [frost] là bản nhỏ đã nhoè cho các mặt kính. */
    class Loaded(val sharp: Bitmap, val frost: Bitmap)

    val builtIn = listOf(
        Item("peaks", "Núi xanh", R.drawable.wp_peaks),
        Item("dawn", "Bình minh", R.drawable.wp_dawn),
        Item("dunes", "Đồi cát", R.drawable.wp_dunes),
        Item("forest", "Rừng sớm", R.drawable.wp_forest),
        Item("dusk", "Hoàng hôn", R.drawable.wp_dusk),
        Item("night", "Đêm trăng", R.drawable.wp_night)
    )

    private fun customFile(context: Context) = File(context.filesDir, "wallpaper.jpg")

    fun hasCustom(context: Context): Boolean = customFile(context).exists()

    fun load(context: Context, id: String, screenW: Int, screenH: Int): Loaded {
        val source = (if (id == CUSTOM) decodeFile(context, screenW, screenH) else null)
            ?: decodeBuiltIn(context, id, screenW, screenH)
        val fitted = centerCrop(source, screenW, screenH)
        if (fitted !== source) source.recycle()
        val frost = blur(fitted)
        // Bitmap HARDWARE chỉ nằm trong bộ nhớ đồ hoạ, không giữ thêm một bản trong RAM
        val hardware = runCatching { fitted.copy(Bitmap.Config.HARDWARE, false) }.getOrNull()
        if (hardware != null) fitted.recycle()
        return Loaded(hardware ?: fitted, frost)
    }

    fun thumbnail(context: Context, id: String): Bitmap? {
        val options = BitmapFactory.Options().apply { inSampleSize = 6 }
        return if (id == CUSTOM) {
            BitmapFactory.decodeFile(customFile(context).path, options)
        } else {
            BitmapFactory.decodeResource(context.resources, item(id).res, options)
        }
    }

    /** Thu ảnh về đúng cỡ màn rồi lưu riêng, không phụ thuộc file gốc (có thể nằm trên USB). */
    fun importCustom(context: Context, uri: Uri, screenW: Int, screenH: Int): Boolean = runCatching {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample(bounds.outWidth, bounds.outHeight, screenW, screenH)
        }
        val source = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: return@runCatching false
        val fitted = centerCrop(source, screenW, screenH)
        val temp = File(context.filesDir, "wallpaper.tmp")
        temp.outputStream().use { fitted.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        temp.renameTo(customFile(context))
    }.getOrDefault(false)

    private fun item(id: String): Item = builtIn.firstOrNull { it.id == id } ?: builtIn[0]

    private fun decodeBuiltIn(context: Context, id: String, w: Int, h: Int): Bitmap =
        BitmapFactory.decodeResource(
            context.resources, item(id).res,
            BitmapFactory.Options().apply { inSampleSize = sample(1920, 1200, w, h) }
        )

    private fun decodeFile(context: Context, w: Int, h: Int): Bitmap? {
        val path = customFile(context).path
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, options)
        if (options.outWidth <= 0) return null
        options.inSampleSize = sample(options.outWidth, options.outHeight, w, h)
        options.inJustDecodeBounds = false
        return BitmapFactory.decodeFile(path, options)
    }

    private fun sample(srcW: Int, srcH: Int, w: Int, h: Int): Int {
        var n = 1
        while (srcW / (n * 2) >= w && srcH / (n * 2) >= h) n *= 2
        return n
    }

    private fun centerCrop(src: Bitmap, w: Int, h: Int): Bitmap {
        if (src.width == w && src.height == h) return src
        val scale = max(w / src.width.toFloat(), h / src.height.toFloat())
        val cw = (w / scale).toInt().coerceIn(1, src.width)
        val ch = (h / scale).toInt().coerceIn(1, src.height)
        val left = (src.width - cw) / 2
        val top = (src.height - ch) / 2
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(
            src, Rect(left, top, left + cw, top + ch), Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG)
        )
        return out
    }

    /** Thu nhỏ rồi làm nhoè hộp 3 lượt trên ảnh khoảng 120x75: mất vài mili giây. */
    private fun blur(src: Bitmap): Bitmap {
        val half = Bitmap.createScaledBitmap(src, max(2, src.width / 4), max(2, src.height / 4), true)
        val small = Bitmap.createScaledBitmap(half, max(2, src.width / 16), max(2, src.height / 16), true)
        if (half !== small && half !== src) half.recycle()
        val w = small.width
        val h = small.height
        var a = IntArray(w * h)
        var b = IntArray(w * h)
        small.getPixels(a, 0, w, 0, 0, w, h)
        repeat(3) {
            boxPass(a, b, w, h, 1, w)
            boxPass(b, a, h, w, w, 1)
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(a, 0, w, 0, 0, w, h)
        return out
    }

    private fun boxPass(src: IntArray, dst: IntArray, length: Int, lines: Int, step: Int, lineStep: Int) {
        val radius = 3
        val size = radius * 2 + 1
        for (line in 0 until lines) {
            val start = line * lineStep
            for (i in 0 until length) {
                var r = 0
                var g = 0
                var b = 0
                for (k in -radius..radius) {
                    val c = src[start + (i + k).coerceIn(0, length - 1) * step]
                    r += (c shr 16) and 0xFF
                    g += (c shr 8) and 0xFF
                    b += c and 0xFF
                }
                dst[start + i * step] = (0xFF shl 24) or ((r / size) shl 16) or ((g / size) shl 8) or (b / size)
            }
        }
    }
}
