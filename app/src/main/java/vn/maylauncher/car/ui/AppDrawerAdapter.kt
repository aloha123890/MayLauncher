package vn.maylauncher.car.ui

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Outline
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import androidx.core.graphics.drawable.toBitmap
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vn.maylauncher.car.databinding.ItemAppBinding

/** Danh sách chỉ giữ tên và component; icon nạp khi ô hiện ra. */
data class InstalledApp(
    val label: String,
    val packageName: String,
    val component: ComponentName
)

class IconLoader(
    context: Context,
    private val scope: CoroutineScope,
    maxKb: Int
) {
    private val pm = context.packageManager
    private val sizePx = (58 * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
    private val cache = object : LruCache<ComponentName, Bitmap>(maxKb) {
        override fun sizeOf(key: ComponentName, value: Bitmap): Int =
            (value.byteCount / 1024).coerceAtLeast(1)
    }

    fun cached(component: ComponentName): Bitmap? = cache.get(component)

    fun load(component: ComponentName, onReady: (Bitmap) -> Unit): Job = scope.launch {
        val bmp = withContext(Dispatchers.Default) {
            runCatching { pm.getActivityIcon(component).toBitmap(sizePx, sizePx) }.getOrNull()
        }
        if (bmp != null) {
            cache.put(component, bmp)
            onReady(bmp)
        }
    }

    fun resize(maxKb: Int) = cache.resize(maxKb)

    fun clear() = cache.evictAll()
}

class AppDrawerAdapter(
    private val icons: IconLoader,
    private val onClick: (InstalledApp) -> Unit,
    private val onLongClick: (InstalledApp) -> Unit
) : RecyclerView.Adapter<AppDrawerAdapter.VH>() {

    private var items: List<InstalledApp> = emptyList()

    fun submitList(newItems: List<InstalledApp>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val holder = VH(ItemAppBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        val root = holder.binding.root
        val icon = holder.binding.ivAppIcon
        icon.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, view.width * 0.23f)
            }
        }
        icon.clipToOutline = true
        root.setOnClickListener { items.getOrNull(holder.adapterPosition)?.let(onClick) }
        root.setOnLongClickListener {
            items.getOrNull(holder.adapterPosition)?.let(onLongClick)
            true
        }
        return holder
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val app = items[position]
        holder.iconJob?.cancel()
        holder.iconJob = null
        holder.binding.tvAppLabel.text = app.label
        val ready = icons.cached(app.component)
        holder.binding.ivAppIcon.setImageBitmap(ready)
        if (ready == null) {
            holder.iconJob = icons.load(app.component) { holder.binding.ivAppIcon.setImageBitmap(it) }
        }
    }

    override fun onViewRecycled(holder: VH) {
        holder.iconJob?.cancel()
        holder.iconJob = null
        holder.binding.ivAppIcon.setImageDrawable(null)
    }

    override fun getItemCount(): Int = items.size

    class VH(val binding: ItemAppBinding) : RecyclerView.ViewHolder(binding.root) {
        var iconJob: Job? = null
    }
}
