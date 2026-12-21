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
import android.os.Handler
import android.os.Looper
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
 * Hosts real Android apps inside a SurfaceView via VirtualDisplay (System UID).
 * Compatible with Android 9 (head units) through Android 16 (desktop/emulator).
 */
class EmbeddedAppHost(
    private val context: Context,
    private val surfaceView: SurfaceView,
    private val onStatusChanged: (String) -> Unit
) {
    private val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var virtualDisplay: VirtualDisplay? = null
    private var currentPackage: String? = null
    private var currentDpi: Int = 240
    private var surfaceReady = false
    private var lastWidth = 0
    private var lastHeight = 0
    private var lastDpi = 0

    val isSystemCapable: Boolean
        get() = Process.myUid() == Process.SYSTEM_UID

    init {
        surfaceView.isFocusable = true
        surfaceView.isFocusableInTouchMode = true

        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                surfaceReady = true
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                if (width <= 0 || height <= 0) return
                surfaceReady = true
                val needsRecreate = virtualDisplay == null ||
                    width != lastWidth ||
                    height != lastHeight ||
                    currentDpi != lastDpi

                if (needsRecreate) {
                    recreateVirtualDisplay(width, height)
                }
                currentPackage?.let { pkg ->
                    scheduleLaunchIntoVirtualDisplay(pkg, 180L)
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
            if (surfaceReady && surfaceView.width > 0 && surfaceView.height > 0) {
                if (virtualDisplay == null || currentDpi != lastDpi) {
                    recreateVirtualDisplay(surfaceView.width, surfaceView.height)
                }
                scheduleLaunchIntoVirtualDisplay(packageName, 120L)
            }
            return true
        }

        return launchFallback(packageName)
    }

    fun updateDpi(newDpi: Int) {
        currentDpi = newDpi
        if (isSystemCapable && surfaceReady && surfaceView.width > 0 && surfaceView.height > 0) {
            recreateVirtualDisplay(surfaceView.width, surfaceView.height)
            currentPackage?.let { scheduleLaunchIntoVirtualDisplay(it, 180L) }
        }
    }

    fun sendBackKey() {
        val vd = virtualDisplay ?: return
        if (!isSystemCapable) return
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(
            now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK,
            0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD
        )
        val up = KeyEvent(
            now, now + 30, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK,
            0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD
        )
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
        mainHandler.removeCallbacksAndMessages(null)
        releaseVirtualDisplay()
    }

    private fun scheduleLaunchIntoVirtualDisplay(packageName: String, delayMs: Long) {
        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.postDelayed({
            launchIntoVirtualDisplay(packageName)
        }, delayMs)
    }

    private fun recreateVirtualDisplay(width: Int, height: Int) {
        releaseVirtualDisplay()
        val surface = surfaceView.holder.surface
        if (width <= 0 || height <= 0 || surface == null || !surface.isValid) return

        // Base flags valid from Android 9+ (NO PRESENTATION flag so normal Activities render cleanly)
        val baseFlags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            FLAG_SUPPORTS_TOUCH or
            FLAG_DESTROY_CONTENT_ON_REMOVAL

        var enhancedFlags = baseFlags
        if (Build.VERSION.SDK_INT >= 30) {
            enhancedFlags = enhancedFlags or FLAG_TRUSTED
        }
        if (Build.VERSION.SDK_INT >= 31) {
            enhancedFlags = enhancedFlags or FLAG_OWN_DISPLAY_GROUP
        }

        virtualDisplay = try {
            displayManager.createVirtualDisplay(
                "MayLauncherPiP", width, height, currentDpi, surface, enhancedFlags
            )
        } catch (e: SecurityException) {
            Log.w(TAG, "Enhanced VirtualDisplay flags rejected, retrying with baseFlags: ${e.message}")
            try {
                displayManager.createVirtualDisplay(
                    "MayLauncherPiP", width, height, currentDpi, surface, baseFlags
                )
            } catch (e2: Exception) {
                Log.e(TAG, "createVirtualDisplay failed completely", e2)
                onStatusChanged("Lỗi tạo VirtualDisplay: ${e2.message}")
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "createVirtualDisplay failed", e)
            onStatusChanged("Lỗi tạo VirtualDisplay: ${e.message}")
            null
        }

        if (virtualDisplay != null) {
            lastWidth = width
            lastHeight = height
            lastDpi = currentDpi
            onStatusChanged("VD #${virtualDisplay?.display?.displayId} (${width}x${height} @ ${currentDpi}dpi)")
        }
    }

    private fun releaseVirtualDisplay() {
        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        } finally {
            virtualDisplay = null
            lastWidth = 0
            lastHeight = 0
            lastDpi = 0
        }
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun launchIntoVirtualDisplay(packageName: String): Boolean {
        val vd = virtualDisplay ?: return false
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        launchIntent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        )
        return try {
            val options = ActivityOptions.makeBasic()
            options.launchDisplayId = vd.display.displayId
            // Force WINDOWING_MODE_FULLSCREEN (1) inside VirtualDisplay so desktop-mode ROMs don't float it
            runCatching {
                val method = ActivityOptions::class.java.getMethod(
                    "setLaunchWindowingMode",
                    Int::class.javaPrimitiveType
                )
                method.invoke(options, 1)
            }
            context.startActivity(launchIntent, options.toBundle())
            onStatusChanged("Đang nhúng trong VD #${vd.display.displayId}")
            true
        } catch (e: Exception) {
            Log.e(TAG, "launchIntoVirtualDisplay failed for $packageName", e)
            onStatusChanged("Không nhúng được PiP: ${e.message}")
            false
        }
    }

    private fun launchFallback(packageName: String): Boolean {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            val loc = IntArray(2)
            surfaceView.getLocationOnScreen(loc)
            val bounds = Rect(
                loc[0], loc[1],
                loc[0] + surfaceView.width.coerceAtLeast(800),
                loc[1] + surfaceView.height.coerceAtLeast(600)
            )
            val options = ActivityOptions.makeBasic()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                options.launchBounds = bounds
            }
            context.startActivity(launchIntent, options.toBundle())
            onStatusChanged("Đang mở chế độ Standard (không phải System UID)")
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
            injectMethod.invoke(im, event, 0)
        } catch (e: Exception) {
            Log.w(TAG, "injectInputEvent unavailable: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "EmbeddedAppHost"
        private const val FLAG_SUPPORTS_TOUCH = 1 shl 6
        private const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        private const val FLAG_TRUSTED = 1 shl 10
        private const val FLAG_OWN_DISPLAY_GROUP = 1 shl 11
    }
}
