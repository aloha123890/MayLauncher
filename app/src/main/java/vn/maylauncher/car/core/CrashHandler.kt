package vn.maylauncher.car.core

import android.content.Context
import android.content.Intent
import android.os.Build
import vn.maylauncher.car.BuildConfig
import vn.maylauncher.car.ui.CrashActivity
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Captures uncaught crashes with head unit hardware metadata (SDM450, SDK, resolution, etc.)
 * into app-private filesDir/crash_logs/ for future remote diagnostics.
 */
object CrashHandler {
    /** Vừa lỗi trong vòng một phút trước. */
    fun crashedRecently(context: Context): Boolean {
        val at = context.getSharedPreferences("may_crash", Context.MODE_PRIVATE).getLong("at", 0L)
        return System.currentTimeMillis() - at in 0..60_000L
    }

    fun install(context: Context) {
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            var shown = false
            try {
                val logDir = File(context.filesDir, "crash_logs").apply { mkdirs() }
                val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val logFile = File(logDir, "crash_$ts.txt")
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val report = buildString {
                    appendLine("May Launcher Crash Report")
                    appendLine("Time: $ts")
                    appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.BOARD}/${Build.HARDWARE})")
                    appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
                    appendLine("Build: ${Build.DISPLAY}")
                    appendLine("Thread: ${thread.name}")
                    appendLine("--- STACKTRACE ---")
                    append(sw.toString())
                }
                runCatching { logFile.writeText(report) }
                // Lần mở kế tiếp sẽ không tự chạy lại app trong khung, tránh lỗi lặp vô hạn
                context.getSharedPreferences("may_crash", Context.MODE_PRIVATE)
                    .edit().putLong("at", System.currentTimeMillis()).commit()
                // Đưa nguyên nhân gốc lên đầu, bỏ các dòng của hệ thống cho dễ chụp
                var cause: Throwable = throwable
                while (true) cause = cause.cause ?: break
                val brief = buildString {
                    appendLine("v${BuildConfig.VERSION_NAME} ${BuildConfig.FLAVOR_KEY} | Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT}) | ${Build.MODEL}")
                    appendLine()
                    appendLine(cause.toString())
                    cause.stackTrace.take(14).forEach { appendLine("  at $it") }
                    appendLine()
                    appendLine("--- Đầy đủ ---")
                    append(sw.toString().take(20_000))
                }
                context.startActivity(
                    Intent(context, CrashActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        .putExtra(CrashActivity.EXTRA_REPORT, brief)
                )
                shown = true
            } catch (_: Exception) {
            } finally {
                if (shown) {
                    android.os.Process.killProcess(android.os.Process.myPid())
                    kotlin.system.exitProcess(10)
                } else {
                    defaultHandler?.uncaughtException(thread, throwable)
                }
            }
        }
    }
}
