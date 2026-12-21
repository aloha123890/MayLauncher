package vn.maylauncher.car.core

import android.content.Context
import android.os.Build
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
    fun install(context: Context) {
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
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
                logFile.writeText(report)
            } catch (_: Exception) {
            } finally {
                defaultHandler?.uncaughtException(thread, throwable)
            }
        }
    }
}
