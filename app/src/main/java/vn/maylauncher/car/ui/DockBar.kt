package vn.maylauncher.car.ui

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Outline
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Job
import vn.maylauncher.car.R
import vn.maylauncher.car.core.LauncherPrefs
import vn.maylauncher.car.ui.glass.Glass

/** Nút có sẵn của launcher trên dock. */
enum class DockButton(val id: String, val label: String, val icon: Int, val top: Long, val bottom: Long) {
    MAP("map", "Bản đồ", R.drawable.ic_dock_map, 0xFF34C77B, 0xFF0E9A57),
    MUSIC("music", "Nhạc", R.drawable.ic_dock_music, 0xFFFF5C7C, 0xFFE8274F),
    CAR("car", "Xe", R.drawable.ic_dock_car, 0xFFFF9A4D, 0xFFF0652B),
    APPS("apps", "Kho ứng dụng", R.drawable.ic_dock_apps, 0xFF34435C, 0xFF1C2739),
    LAYOUT("layout", "Bố cục khung", R.drawable.ic_dock_layout, 0xFF8F6BFF, 0xFF6440E0),
    SCREEN("screen", "Màn phụ", R.drawable.ic_dock_screen, 0xFF4AA3FF, 0xFF1F6FE5),
    CONTROLS("controls", "Bảng điều khiển", R.drawable.ic_dock_controls, 0xFF2CC5D2, 0xFF0F93A8),
    SETTINGS("settings", "Cài đặt", R.drawable.ic_dock_settings, 0xFF64748C, 0xFF3E4B60);

    companion object {
        fun of(id: String): DockButton? = values().firstOrNull { it.id == id }
    }
}

/**
 * Dãy nút của dock: chạm để mở, giữ rồi kéo để đổi chỗ, giữ rồi thả tại chỗ để mở tuỳ chọn.
 * Nhiều nút quá thì vuốt để cuộn. Nút cộng luôn nằm cuối.
 */
class DockBar(
    private val list: RecyclerView,
    private val prefs: LauncherPrefs,
    private val icons: () -> IconLoader,
    private val onClick: (String) -> Unit,
    private val onOptions: (String) -> Unit,
    private val onAdd: () -> Unit
) {
    private val items = ArrayList<String>()
    private val adapter = DockAdapter()

    init {
        items.addAll(prefs.dockItems)
        list.adapter = adapter
        list.itemAnimator?.changeDuration = 0
        list.overScrollMode = View.OVER_SCROLL_NEVER
        ItemTouchHelper(Dragger()).attachToRecyclerView(list)
    }

    fun setHorizontal(horizontal: Boolean) {
        list.layoutManager = LinearLayoutManager(
            list.context, if (horizontal) RecyclerView.HORIZONTAL else RecyclerView.VERTICAL, false
        )
    }

    fun contains(item: String): Boolean = item in items

    fun add(item: String) {
        if (item in items) return
        items.add(item)
        save()
        adapter.notifyItemInserted(items.size - 1)
        list.scrollToPosition(items.size)
    }

    fun remove(item: String) {
        val index = items.indexOf(item)
        if (index < 0) return
        items.removeAt(index)
        save()
        adapter.notifyItemRemoved(index)
    }

    /** Vẽ lại sau khi đổi tông màu hoặc danh sách ứng dụng. */
    fun refresh() = adapter.notifyDataSetChanged()

    private fun save() {
        prefs.dockItems = items
    }

    private inner class DockAdapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount(): Int = items.size + 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder = Holder.create(parent.context)

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.job?.cancel()
            holder.job = null
            val image = holder.image
            val ctx = image.context
            val item = items.getOrNull(position)
            image.setPadding(holder.pad, holder.pad, holder.pad, holder.pad)
            image.scaleType = ImageView.ScaleType.FIT_CENTER
            if (item == null) {
                image.background = Glass.button(ctx, radiusDp = 18f)
                image.setImageResource(R.drawable.ic_add)
                image.contentDescription = "Thêm nút"
                image.setOnClickListener { onAdd() }
                return
            }
            image.setOnClickListener { onClick(item) }
            val button = DockButton.of(item)
            if (button != null) {
                image.background = Glass.colored(ctx, button.top.toInt(), button.bottom.toInt())
                image.setImageResource(button.icon)
                image.contentDescription = button.label
                return
            }
            val pkg = item.removePrefix(APP)
            image.background = null
            image.setPadding(0, 0, 0, 0)
            image.setImageDrawable(null)
            image.contentDescription = pkg
            val component: ComponentName? = ctx.packageManager.getLaunchIntentForPackage(pkg)?.component
            if (component == null) {
                image.background = Glass.button(ctx, radiusDp = 18f) // ứng dụng đã gỡ
                return
            }
            val ready: Bitmap? = icons().cached(component)
            if (ready != null) image.setImageBitmap(ready)
            else holder.job = icons().load(component) { image.setImageBitmap(it) }
        }

        override fun onViewRecycled(holder: Holder) {
            holder.job?.cancel()
            holder.job = null
        }
    }

    private class Holder(root: View, val image: ImageView, val pad: Int) : RecyclerView.ViewHolder(root) {
        var job: Job? = null

        companion object {
            fun create(ctx: Context): Holder {
                val d = ctx.resources.displayMetrics.density
                val image = ImageView(ctx)
                image.outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, 18f * d)
                    }
                }
                image.clipToOutline = true
                val size = (58 * d).toInt()
                val cell = (66 * d).toInt()
                val root = FrameLayout(ctx)
                root.layoutParams = RecyclerView.LayoutParams(cell, cell)
                root.addView(image, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
                return Holder(root, image, (13 * d).toInt())
            }
        }
    }

    private inner class Dragger : ItemTouchHelper.Callback() {
        private var moved = false

        override fun getMovementFlags(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
            if (viewHolder.adapterPosition !in items.indices) return 0
            return makeMovementFlags(
                ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT, 0
            )
        }

        override fun onMove(
            recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder
        ): Boolean {
            val from = viewHolder.adapterPosition
            val to = target.adapterPosition
            if (from !in items.indices || to !in items.indices) return false
            items.add(to, items.removeAt(from))
            adapter.notifyItemMoved(from, to)
            moved = true
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

        override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
            super.onSelectedChanged(viewHolder, actionState)
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
                moved = false
                viewHolder.itemView.animate().scaleX(1.12f).scaleY(1.12f).setDuration(100L).start()
            }
        }

        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            viewHolder.itemView.animate().scaleX(1f).scaleY(1f).setDuration(100L).start()
            if (moved) save() else items.getOrNull(viewHolder.adapterPosition)?.let(onOptions)
        }
    }

    companion object {
        const val APP = "app:"
    }
}
