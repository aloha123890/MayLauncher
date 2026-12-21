package vn.maylauncher.car.ui

import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import vn.maylauncher.car.databinding.ItemAppBinding

data class InstalledApp(
    val label: String,
    val packageName: String,
    val icon: Drawable
)

class AppDrawerAdapter(
    private val onClick: (InstalledApp) -> Unit,
    private val onLongClick: (InstalledApp) -> Unit
) : RecyclerView.Adapter<AppDrawerAdapter.VH>() {

    private val items = mutableListOf<InstalledApp>()

    fun submitList(newItems: List<InstalledApp>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemAppBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val app = items[position]
        holder.binding.ivAppIcon.setImageDrawable(app.icon)
        holder.binding.tvAppLabel.text = app.label
        holder.binding.root.setOnClickListener { onClick(app) }
        holder.binding.root.setOnLongClickListener {
            onLongClick(app)
            true
        }
    }

    override fun getItemCount(): Int = items.size

    class VH(val binding: ItemAppBinding) : RecyclerView.ViewHolder(binding.root)
}
