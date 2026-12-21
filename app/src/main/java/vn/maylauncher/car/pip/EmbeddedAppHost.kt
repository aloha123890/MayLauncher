package vn.maylauncher.car.pip

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.graphics.SurfaceTexture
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
import android.view.Surface
import android.view.TextureView
import android.view.View

/**
 * Multi-PiP VirtualDisplay host backed by TextureView so up to 3 apps run simultaneously,
 * overlays (App Drawer / Settings Dialog) draw cleanly on top, and touch coordinates map 1:1 per slot.
 */
class EmbeddedAppHost(
    private val context: Context,
    private val slotIndex: Int,
    private val textureView: TextureView,
    private val onStatusChanged: (String) -> Unit
) {
    private val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var virtualDisplay: VirtualDisplay? = null
    private var outputSurface: Surface? = null
    private var currentPackage: String? = null
    private var currentDpi: Int = 240
    private var lastWidth = 0
    private var lastHeight = 0

    val isSystemCapable: Boolean
        get() = Process.myUid() == Process.SYSTEM_UID

    init {
        textureView.isFocusable = true
        textureView.isFocusableInTouchMode = true

        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                if (width <= 0 || height <= 0) return
                ensureVirtualDisplay(st, width, height)
                currentPackage?.let { pkg ->
                    scheduleLaunchIntoVirtualDisplay(pkg, 180L)
                }
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                if (width <= 0 || height <= 0) return
                st.setDefaultBufferSize(width, height)
                val vd = virtualDisplay
                if (vd != null) {
                    runCatching {
                        vd.resize(width, height, currentDpi)
                        lastWidth = width
                        lastHeight = height
                    }.onFailure {
                        ensureVirtualDisplay(st, width, height)
                        currentPackage?.let { pkg -> scheduleLaunchIntoVirtualDisplay(pkg, 160L) }
                    }
                } else if (currentPackage != null) {
                    ensureVirtualDisplay(st, width, height)
                    currentPackage?.let { pkg -> scheduleLaunchIntoVirtualDisplay(pkg, 160L) }
                }
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                releaseVirtualDisplay()
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }

        textureView.setOnTouchListener { _, event ->
            val vd = virtualDisplay ?: return@setOnTouchListener false
            if (!isSystemCapable) return@setOnTouchListener false
            forwardTouchEvent(event, vd.display.displayId)
            true
        }
    }

    fun embedPackage(packageName: String, dpi: Int, delayMs: Long = 140L): Boolean {
        currentPackage = packageName
        currentDpi = dpi

        if (isSystemCapable) {
            textureView.visibility = View.VISIBLE
            val st = textureView.surfaceTexture
            if (textureView.isAvailable && st != null && textureView.width > 0 && textureView.height > 0) {
                if (virtualDisplay == null) {
                    ensureVirtualDisplay(st, textureView.width, textureView.height)
                } else {
                    runCatching {
                        virtualDisplay?.resize(textureView.width, textureView.height, currentDpi)
                    }
                }
                scheduleLaunchIntoVirtualDisplay(packageName, delayMs)
            }
            return true
        }

        return launchFallback(packageName)
    }

    fun clearSlot() {
        currentPackage = null
        mainHandler.removeCallbacksAndMessages(null)
        releaseVirtualDisplay()
        textureView.visibility = View.GONE
    }

    fun updateDpi(newDpi: Int) {
        currentDpi = newDpi
        val vd = virtualDisplay
        if (isSystemCapable && vd != null && lastWidth > 0 && lastHeight > 0) {
            runCatching {
                vd.resize(lastWidth, lastHeight, currentDpi)
            }.onFailure {
                val st = textureView.surfaceTexture
                if (st != null && textureView.width > 0 && textureView.height > 0) {
                    ensureVirtualDisplay(st, textureView.width, textureView.height)
                    currentPackage?.let { scheduleLaunchIntoVirtualDisplay(it, 180L) }
                }
            }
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

    private fun ensureVirtualDisplay(st: SurfaceTexture, width: Int, height: Int) {
        releaseVirtualDisplay()
        if (width <= 0 || height <= 0) return

        st.setDefaultBufferSize(width, height)
        val surface = Surface(st)
        outputSurface = surface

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

        val vdName = "MayLauncherPiP_$slotIndex"
        virtualDisplay = try {
            displayManager.createVirtualDisplay(
                vdName, width, height, currentDpi, surface, enhancedFlags
            )
        } catch (e: SecurityException) {
            Log.w(TAG, "Slot $slotIndex enhanced flags rejected, retrying baseFlags: ${e.message}")
            try {
                displayManager.createVirtualDisplay(
                    vdName, width, height, currentDpi, surface, baseFlags
                )
            } catch (e2: Exception) {
                Log.e(TAG, "Slot $slotIndex createVirtualDisplay failed", e2)
                onStatusChanged("PiP $slotIndex lỗi tạo màn ảo: ${e2.message}")
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Slot $slotIndex createVirtualDisplay failed", e)
            onStatusChanged("PiP $slotIndex lỗi: ${e.message}")
            null
        }

        if (virtualDisplay != null) {
            lastWidth = width
            lastHeight = height
            onStatusChanged("PiP $slotIndex • VD #${virtualDisplay?.display?.displayId} (${width}x${height})")
        }
    }

    private fun releaseVirtualDisplay() {
        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        } finally {
            virtualDisplay = null
        }
        try {
            outputSurface?.release()
        } catch (_: Exception) {
        } finally {
            outputSurface = null
            lastWidth = 0
            lastHeight = 0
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
            runCatching {
                val method = ActivityOptions::class.java.getMethod(
                    "setLaunchWindowingMode",
                    Int::class.javaPrimitiveType
                )
                method.invoke(options, 1) // WINDOWING_MODE_FULLSCREEN inside VirtualDisplay
            }
            context.startActivity(launchIntent, options.toBundle())
            true
        } catch (e: Exception) {
            Log.e(TAG, "Slot $slotIndex launch failed for $packageName", e)
            onStatusChanged("PiP $slotIndex không nhúng được: ${e.message}")
            false
        }
    }

    private fun launchFallback(packageName: String): Boolean {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            val loc = IntArray(2)
            textureView.getLocationOnScreen(loc)
            val bounds = Rect(
                loc[0], loc[1],
                loc[0] + textureView.width.coerceAtLeast(600),
                loc[1] + textureView.height.coerceAtLeast(450)
            )
            val options = ActivityOptions.makeBasic()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                options.launchBounds = bounds
            }
            context.startActivity(launchIntent, options.toBundle())
            onStatusChanged("Đang chạy chế độ Standard (không phải System UID)")
            true
        } catch (_: Exception) {
            context.startActivity(launchIntent)
            true
        }
    }

    /**
     * Rebuilds MotionEvent in local [0..width, 0..height] coordinates so touches & pinch-zoom
     * land accurately inside PiP 1, PiP 2, and PiP 3 regardless of screen position.
     */
    private fun forwardTouchEvent(event: MotionEvent, displayId: Int) {
        val count = event.pointerCount.coerceAtLeast(1)
        val props = Array(count) { i ->
            MotionEvent.PointerProperties().also { event.getPointerProperties(i, it) }
        }
        val coords = Array(count) { i ->
            MotionEvent.PointerCoords().also {
                event.getPointerCoords(i, it)
                it.x = event.getX(i)
                it.y = event.getY(i)
            }
        }
        val copy = MotionEvent.obtain(
            event.downTime,
            event.eventTime,
            event.action,
            count,
            props,
            coords,
            event.metaState,
            event.buttonState,
            event.xPrecision,
            event.yPrecision,
            event.deviceId,
            event.edgeFlags,
            InputDevice.SOURCE_TOUCHSCREEN,
            event.flags
        )
        try {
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
