package vn.maylauncher.car.ui

import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Build
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vn.maylauncher.car.R
import vn.maylauncher.car.ui.glass.Glass
import vn.maylauncher.car.ui.glass.GlassStyle
import java.text.Normalizer
import java.util.Locale

/** Bảng chọn thẻ và widget: mỗi mục có hình xem trước, gõ để tìm (không cần dấu). */
class WidgetPicker(
    private val host: FrameLayout,
    private val scope: CoroutineScope,
    private val onClose: () -> Unit
) {
    /** [preview] chạy ở luồng nền. [provider] có giá trị với widget Android. */
    class Entry(
        val label: String,
        val group: String,
        val provider: AppWidgetProviderInfo?,
        val preview: (Context) -> Drawable?,
        val onPick: () -> Unit
    ) {
        val key: String = plain("$label $group")
    }

    private val ctx = host.context
    private val density = ctx.resources.displayMetrics.density
    private var all: List<Entry> = emptyList()
    private var shown: List<Entry> = emptyList()
    private val previews = HashMap<Entry, Drawable>()
    private val adapter = PickerAdapter()
    private var panel: View? = null
    private var empty: TextView? = null
    private var search: EditText? = null

    val isOpen: Boolean get() = panel != null

    fun open(title: String, entries: List<Entry>) {
        all = entries
        shown = entries
        val root = LinearLayout(ctx)
        root.orientation = LinearLayout.VERTICAL
        root.background = Glass.surface(root, GlassStyle.PANEL, 28f)
        root.setPadding(dp(18), dp(16), dp(18), 0)
        root.isClickable = true
        root.isFocusableInTouchMode = true // để bàn phím không tự bật lên

        val top = LinearLayout(ctx)
        top.gravity = Gravity.CENTER_VERTICAL
        top.addView(text(20f, R.color.text_primary, true).apply { text = title })
        val input = EditText(ctx).apply {
            hint = "Tìm nhanh"
            setSingleLine()
            textSize = 16f
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            background = Glass.plain(ctx, GlassStyle.BUTTON, 24f)
            setPadding(dp(20), 0, dp(20), 0)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) = filter(s?.toString().orEmpty())
            })
        }
        search = input
        top.addView(input, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginStart = dp(20)
            marginEnd = dp(12)
        })
        top.addView(ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_close)
            background = Glass.button(ctx, radiusDp = 24f)
            contentDescription = "Đóng"
            setOnClickListener { close() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        root.addView(top)

        val body = FrameLayout(ctx)
        val list = RecyclerView(ctx)
        val columns = (host.rootView.width / dp(240)).coerceIn(2, 6)
        list.layoutManager = GridLayoutManager(ctx, columns)
        list.adapter = adapter
        list.clipToPadding = false
        list.setPadding(0, dp(12), 0, dp(16))
        body.addView(list, FrameLayout.LayoutParams(MATCH, MATCH))
        val none = text(16f, R.color.text_secondary, false)
        none.text = "Không tìm thấy"
        none.visibility = View.GONE
        empty = none
        body.addView(none, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
        root.addView(body, LinearLayout.LayoutParams(MATCH, 0, 1f))

        panel = root
        host.addView(root, FrameLayout.LayoutParams(MATCH, MATCH))
        host.visibility = View.VISIBLE
        root.requestFocus()
        adapter.notifyDataSetChanged()
    }

    fun close() {
        val view = panel ?: return
        hideKeyboard()
        panel = null
        empty = null
        search = null
        host.removeView(view)
        host.visibility = View.GONE
        previews.clear()
        all = emptyList()
        shown = emptyList()
        onClose()
    }

    private fun hideKeyboard() {
        val input = search ?: return
        val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(input.windowToken, 0)
    }

    private fun filter(query: String) {
        val words = plain(query).split(" ").filter { it.isNotBlank() }
        shown = all.filter { entry -> words.all { entry.key.contains(it) } }
        empty?.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }

    private inner class PickerAdapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount(): Int = shown.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val box = LinearLayout(ctx)
            box.orientation = LinearLayout.VERTICAL
            box.background = Glass.button(ctx, radiusDp = 20f)
            box.setPadding(dp(12), dp(12), dp(12), dp(12))
            box.layoutParams = RecyclerView.LayoutParams(MATCH, WRAP).apply {
                setMargins(dp(5), dp(5), dp(5), dp(5))
            }
            val stage = FrameLayout(ctx)
            stage.setBackgroundResource(R.drawable.bg_preview)
            stage.clipToOutline = true
            box.addView(stage, LinearLayout.LayoutParams(MATCH, dp(128)))
            val label = text(15f, R.color.text_primary, true).apply { maxLines = 1 }
            box.addView(label, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
            val group = text(12f, R.color.text_secondary, false).apply { maxLines = 1 }
            box.addView(group, LinearLayout.LayoutParams(MATCH, WRAP))
            return Holder(box, stage, label, group)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val entry = shown[position]
            holder.job?.cancel()
            holder.label.text = entry.label
            holder.group.text = entry.group
            holder.stage.removeAllViews()
            holder.itemView.setOnClickListener {
                close()
                entry.onPick()
            }
            if (showLiveLayout(entry, holder.stage)) return
            val ready = previews[entry]
            if (ready != null) {
                showImage(ready, holder.stage)
                return
            }
            holder.job = scope.launch {
                val image = withContext(Dispatchers.Default) { runCatching { entry.preview(ctx) }.getOrNull() }
                if (image != null && isOpen) {
                    previews[entry] = image
                    showImage(image, holder.stage)
                }
            }
        }

        override fun onViewRecycled(holder: Holder) {
            holder.job?.cancel()
            holder.stage.removeAllViews()
        }
    }

    /** Từ Android 12 nhiều ứng dụng chỉ kèm bố cục xem trước, không kèm ảnh. */
    private fun showLiveLayout(entry: Entry, stage: FrameLayout): Boolean {
        val info = entry.provider ?: return false
        if (Build.VERSION.SDK_INT < 31 || info.previewLayout == 0) return false
        return runCatching {
            val view = RemoteViews(info.provider.packageName, info.previewLayout).apply(ctx, stage)
            stage.addView(view, FrameLayout.LayoutParams(MATCH, MATCH, Gravity.CENTER))
            // Che lại để chạm vào hình cũng là chọn widget
            val cover = View(ctx)
            cover.isClickable = true
            cover.setOnClickListener { (stage.parent as? View)?.performClick() }
            stage.addView(cover, FrameLayout.LayoutParams(MATCH, MATCH))
        }.isSuccess.also { if (!it) stage.removeAllViews() }
    }

    private fun showImage(image: Drawable, stage: FrameLayout) {
        stage.removeAllViews()
        val view = ImageView(ctx)
        view.scaleType = ImageView.ScaleType.FIT_CENTER
        view.setPadding(dp(6), dp(6), dp(6), dp(6))
        view.setImageDrawable(image)
        stage.addView(view, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    private class Holder(root: View, val stage: FrameLayout, val label: TextView, val group: TextView) :
        RecyclerView.ViewHolder(root) {
        var job: Job? = null
    }

    private fun text(sp: Float, color: Int, bold: Boolean): TextView = TextView(ctx).apply {
        textSize = sp
        setTextColor(ContextCompat.getColor(ctx, color))
        ellipsize = android.text.TextUtils.TruncateAt.END
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    companion object {
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

        /** Bỏ dấu tiếng Việt và đưa về chữ thường để gõ không dấu vẫn tìm ra. */
        fun plain(value: String): String =
            Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
                .replace(Regex("\\p{Mn}+"), "")
                .replace('đ', 'd')
    }
}
