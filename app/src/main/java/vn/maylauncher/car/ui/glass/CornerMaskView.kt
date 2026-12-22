package vn.maylauncher.car.ui.glass

import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * Bo góc cho hình của app trong khung. Hình nằm ở lớp riêng của hệ thống nên không cắt trực tiếp được;
 * view này vẽ đè đúng phần kính của khung lên bốn góc.
 */
class CornerMaskView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    /** Khung kính chứa view này, dùng lại nền của nó để góc liền màu. */
    var frame: View? = null

    /** Lớp ảnh nền: góc dưới của hình nằm ngoài viền bo của khung nên phải lấy lại ảnh nền ở đó. */
    var backdrop: View? = null

    private val corners = Path()
    private val radius = 18f * resources.displayMetrics.density
    private val mine = IntArray(2)
    private val its = IntArray(2)
    private val other = IntArray(2)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val rect = RectF(0f, 0f, w.toFloat(), h.toFloat())
        corners.reset()
        corners.fillType = Path.FillType.EVEN_ODD
        corners.addRect(rect, Path.Direction.CW)
        corners.addRoundRect(rect, radius, radius, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        val source = frame ?: return
        val glass = source.background ?: return
        getLocationInWindow(mine)
        source.getLocationInWindow(its)
        canvas.save()
        canvas.clipPath(corners)
        backdrop?.let { base ->
            val wallpaper = base.background ?: return@let
            base.getLocationInWindow(other)
            canvas.save()
            canvas.translate((other[0] - mine[0]).toFloat(), (other[1] - mine[1]).toFloat())
            wallpaper.draw(canvas)
            canvas.restore()
        }
        canvas.translate((its[0] - mine[0]).toFloat(), (its[1] - mine[1]).toFloat())
        glass.draw(canvas)
        canvas.restore()
    }
}
