package vn.maylauncher.car.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Hiện nguyên nhân khi launcher bị lỗi. Chạy ở tiến trình riêng và không dùng gì của launcher. */
class CrashActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Color.WHITE)
        root.setPadding(pad, pad, pad, pad)

        val title = TextView(this)
        title.text = "May Launcher gặp lỗi. Chụp màn này gửi để sửa."
        title.textSize = 20f
        title.setTextColor(Color.BLACK)
        root.addView(title)

        val retry = Button(this)
        retry.text = "Mở lại"
        retry.setOnClickListener {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
        }
        root.addView(
            retry,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        val report = TextView(this)
        report.text = intent.getStringExtra(EXTRA_REPORT).orEmpty()
        report.textSize = 12f
        report.typeface = Typeface.MONOSPACE
        report.setTextColor(Color.DKGRAY)
        report.setTextIsSelectable(true)
        val scroll = ScrollView(this)
        scroll.addView(report)
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    companion object {
        const val EXTRA_REPORT = "report"
    }
}
