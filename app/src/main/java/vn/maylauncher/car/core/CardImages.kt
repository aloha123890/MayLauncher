package vn.maylauncher.car.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File

/** Ảnh người dùng đặt lên màn phụ. Giữ nền trong suốt nếu ảnh gốc có. */
object CardImages {
    private const val MAX_PX = 1600

    private fun dir(context: Context) = File(context.filesDir, "cards").apply { mkdirs() }

    fun importImage(context: Context, uri: Uri): String? = runCatching {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val options = BitmapFactory.Options().apply { inSampleSize = sample(bounds.outWidth, bounds.outHeight, MAX_PX) }
        val bmp = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: return@runCatching null
        val name = "img_${System.currentTimeMillis()}"
        val format = if (bmp.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
        File(dir(context), name).outputStream().use { bmp.compress(format, 92, it) }
        name
    }.getOrNull()

    fun load(context: Context, name: String, maxPx: Int): Bitmap? = runCatching {
        val path = File(dir(context), name).path
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, options)
        options.inSampleSize = sample(options.outWidth, options.outHeight, maxPx.coerceAtLeast(64))
        options.inJustDecodeBounds = false
        BitmapFactory.decodeFile(path, options)
    }.getOrNull()

    fun delete(context: Context, name: String) {
        File(dir(context), name).delete()
    }

    private fun sample(w: Int, h: Int, max: Int): Int {
        var n = 1
        while (maxOf(w, h) / (n * 2) >= max) n *= 2
        return n
    }
}
