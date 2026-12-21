package vn.maylauncher.car.pip

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.input.InputManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View

/**
 * Hosts real Android apps inside a SurfaceView via VirtualDisplay on Android 9+ (System UID).
 * Safely falls back to Freeform or standard app launch when running without platform signature.
 */
class EmbeddedAppHost(
    private val context: Context,
    private val surfaceView: SurfaceView,
    private val onStatusChanged: (String) -> Unit
) {
    private val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private var virtualDisplay: VirtualDisplay? = null
    private var currentPackage: String? = null
    private var currentDpi: Int = 240
    private var surfaceReady = false

    val isSystemCapable: Boolean
        get() = Process.myUid() == Process.SYSTEM_UID

    init {
        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                surfaceReady = true
                recreateVirtualDisplay()
                currentPackage?.let { launchIntoVirtualDisplay(it) }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                if (width > 0 && height > 0) {
                    recreateVirtualDisplay()
                    currentPackage?.let { launchIntoVirtualDisplay(it) }
                }
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceReady = false
                releaseVirtualDisplay()
            }
        })

        surfaceView.setOnTouchListener { _, event ->
            val vd = virtualDisplay ?: return@setOnTouchListener false
            if (!isSystemCapable) return@setOnTouchListener false
            forwardTouchEvent(event, vd.display.displayId)
            true
        }
    }

    fun embedPackage(packageName: String, dpi: Int): Boolean {
        currentPackage = packageName
        currentDpi = dpi

        if (isSystemCapable) {
            surfaceView.visibility = View.VISIBLE
            if (surfaceReady) {
                recreateVirtualDisplay()
                return launchIntoVirtualDisplay(packageName)
            }
            return true
        }

        // Non-system fallback: try Freeform launch if supported, otherwise open normally
        return launchFallback(packageName)
    }

    fun updateDpi(newDpi: Int) {
        currentDpi = newDpi
        if (isSystemCapable && surfaceReady && currentPackage != null) {
            recreateVirtualDisplay()
            currentPackage?.let { launchIntoVirtualDisplay(it) }
        }
    }

    fun sendBackKey() {
        val vd = virtualDisplay ?: return
        if (!isSystemCapable) return
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
        val up = KeyEvent(now, now + 30, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
        injectEventToDisplay(down, vd.display.displayId)
        injectEventToDisplay(up, vd.display.displayId)
    }

    fun openCurrentFullscreen() {
        val pkg = currentPackage ?: return
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    fun release() {
        releaseVirtualDisplay()
    }

    private fun recreateVirtualDisplay() {
        releaseVirtualDisplay()
        val w = surfaceView.width
        val h = surfaceView.height
        val surface = surfaceView.holder.surface
        if (w <= 0 || h <= 0 || surface == null || !surface.isValid) return

        try {
            // Public presentation + touch flags for system-signed Android 9 VirtualDisplay
            val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
                (1 shl 6) // VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH (hidden on API 28)

            virtualDisplay = displayManager.createVirtualDisplay(
                "MayLauncherPiP",
                w,
                h,
                currentDpi,
                surface,
                flags
            )
            onStatusChanged("PiP VirtualDisplay #${virtualDisplay?.display?.displayId} (${w}x${h})")
        } catch (e: Exception) {
            Log.e(TAG, "createVirtualDisplay failed", e)
            onStatusChanged("Lỗi tạo VirtualDisplay: ${e.message}")
        }
    }

    private fun releaseVirtualDisplay() {
        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        } finally {
            virtualDisplay = null
        }
    }

    private fun launchIntoVirtualDisplay(packageName: String): Boolean {
        val vd = virtualDisplay ?: return false
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        return try {
            val options = ActivityOptions.makeBasic()
            options.launchDisplayId = vd.display.displayId
            context.startActivity(launchIntent, options.toBundle())
            true
        } catch (e: Exception) {
            Log.e(TAG, "launchIntoVirtualDisplay failed for $packageName", e)
            onStatusChanged("Không nhúng được vào PiP: ${e.message}")
            false
        }
    }

    private fun launchFallback(packageName: String): Boolean {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            val loc = IntArray(2)
            surfaceView.getLocationOnScreen(loc)
            val bounds = Rect(loc[0], loc[1], loc[0] + surfaceView.width.coerceAtLeast(800), loc[1] + surfaceView.height.coerceAtLeast(600))
            val options = ActivityOptions.makeBasic()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                options.launchBounds = bounds
            }
            context.startActivity(launchIntent, options.toBundle())
            onStatusChanged("Mở ở chế độ Standard (cài bản System ký khóa AOSP để nhúng cứng vào khung)")
            true
        } catch (_: Exception) {
            context.startActivity(launchIntent)
            true
        }
    }

    @SuppressLint("PrivateApi")
    private fun forwardTouchEvent(event: MotionEvent, displayId: Int) {
        val copy = MotionEvent.obtain(event)
        try {
            copy.source = InputDevice.SOURCE_TOUCHSCREEN
            injectEventToDisplay(copy, displayId)
        } finally {
            copy.recycle()
        }
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun injectEventToDisplay(event: InputEvent, displayId: Int) {
        try {
            val setDisplayId = InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
            setDisplayId.invoke(event, displayId)

            val im = context.getSystemService(Context.INPUT_SERVICE) as InputManager
            val injectMethod = InputManager::class.java.getMethod(
                "injectInputEvent",
                InputEvent::class.java,
                Int::class.javaPrimitiveType
            )
            // INJECT_INPUT_EVENT_MODE_ASYNC = 0
            injectMethod.invoke(im, event, 0)
        } catch (e: Exception) {
            Log.w(TAG, "injectInputEvent unavailable: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "EmbeddedAppHost"
    }
}
