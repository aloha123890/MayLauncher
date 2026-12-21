package vn.maylauncher.car.pip

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Matrix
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
import kotlin.math.min

/**
 * Multi-PiP VirtualDisplay host backed by TextureView.
 * Features:
 * 1) Locks VirtualDisplay orientation to ROTATION_0 via IWindowManager (prevents YouTube fullscreen sideways rotation).
 * 2) DisplayListener safety net counter-rotates TextureView + touch coordinates if an older ROM (Android 9) forces rotation.
 * 3) Supports zero-stutter live drag-resizing via setDragging(true/false) + syncSize().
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
    private var isDragging = false
    private var lockOrientationEnabled = true
    private var inverseTouchMatrix: Matrix? = null

    val isSystemCapable: Boolean
        get() = Process.myUid() == Process.SYSTEM_UID

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            val vd = virtualDisplay ?: return
            if (vd.display.displayId != displayId) return
            if (!lockOrientationEnabled) {
                resetTextureTransform()
                return
            }
            val rot = vd.display.rotation
            if (rot != Surface.ROTATION_0) {
                // Re-assert OS orientation lock first; apply TextureView counter-rotation if ROM ignored lock
                lockDisplayRotation(displayId)
                mainHandler.postDelayed({
                    val curVd = virtualDisplay ?: return@postDelayed
                    if (curVd.display.displayId == displayId) {
                        applyCounterRotationIfNeeded(curVd.display.rotation)
                    }
                }, 120L)
            } else {
                resetTextureTransform()
            }
        }
    }

    init {
        textureView.isFocusable = true
        textureView.isFocusableInTouchMode = true
        displayManager.registerDisplayListener(displayListener, mainHandler)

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
                if (isDragging) return // Defer VirtualDisplay.resize until drag ends for 60fps smoothness
                applySizeToVirtualDisplay(st, width, height)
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

    fun setOrientationLock(enabled: Boolean) {
        lockOrientationEnabled = enabled
        val vd = virtualDisplay ?: return
        if (enabled) {
            lockDisplayRotation(vd.display.displayId)
            applyCounterRotationIfNeeded(vd.display.rotation)
        } else {
            unlockDisplayRotation(vd.display.displayId)
            resetTextureTransform()
        }
    }

    fun setDragging(dragging: Boolean) {
        isDragging = dragging
        if (!dragging) {
            syncSize()
        }
    }

    fun syncSize() {
        val st = textureView.surfaceTexture ?: return
        val w = textureView.width
        val h = textureView.height
        if (w > 0 && h > 0 && textureView.isAvailable) {
            applySizeToVirtualDisplay(st, w, h)
        }
    }

    private fun applySizeToVirtualDisplay(st: SurfaceTexture, width: Int, height: Int) {
        if (width == lastWidth && height == lastHeight && virtualDisplay != null) return
        st.setDefaultBufferSize(width, height)
        val vd = virtualDisplay
        if (vd != null) {
            runCatching {
                vd.resize(width, height, currentDpi)
                lastWidth = width
                lastHeight = height
                if (lockOrientationEnabled) {
                    lockDisplayRotation(vd.display.displayId)
                    applyCounterRotationIfNeeded(vd.display.rotation)
                }
            }.onFailure {
                ensureVirtualDisplay(st, width, height)
                currentPackage?.let { pkg -> scheduleLaunchIntoVirtualDisplay(pkg, 160L) }
            }
        } else if (currentPackage != null) {
            ensureVirtualDisplay(st, width, height)
            currentPackage?.let { pkg -> scheduleLaunchIntoVirtualDisplay(pkg, 160L) }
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
                        lastWidth = textureView.width
                        lastHeight = textureView.height
                    }
                    virtualDisplay?.display?.displayId?.let {
                        if (lockOrientationEnabled) lockDisplayRotation(it)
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
                if (lockOrientationEnabled) lockDisplayRotation(vd.display.displayId)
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

    fun destroy() {
        release()
        runCatching { displayManager.unregisterDisplayListener(displayListener) }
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

        val vd = virtualDisplay
        if (vd != null) {
            lastWidth = width
            lastHeight = height
            if (lockOrientationEnabled) {
                lockDisplayRotation(vd.display.displayId)
            }
            resetTextureTransform()
            onStatusChanged("PiP $slotIndex • VD #${vd.display.displayId} (${width}x${height})")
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
            resetTextureTransform()
        }
    }

    /**
     * Locks VirtualDisplay to ROTATION_0 at WindowManager level so apps (YouTube fullscreen, games)
     * render upright (letterboxed if needed) instead of rotating sideways 90 degrees.
     */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun lockDisplayRotation(displayId: Int) {
        try {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val wm = wmgClass.getMethod("getWindowManagerService").invoke(null) ?: return
            val wmClass = wm.javaClass

            // Android 11+ (API 30+): FIXED_TO_USER_ROTATION_ENABLED = 2
            runCatching {
                wmClass.getMethod(
                    "setFixedToUserRotation",
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType
                ).invoke(wm, displayId, 2)
            }

            // Android 12+ (API 31+): ignore Activity setRequestedOrientation()
            runCatching {
                wmClass.getMethod(
                    "setIgnoreOrientationRequest",
                    Int::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType
                ).invoke(wm, displayId, true)
            }

            // Android 14+ (API 34+): freezeDisplayRotation(displayId, ROTATION_0, caller)
            val frozeWithCaller = runCatching {
                wmClass.getMethod(
                    "freezeDisplayRotation",
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    String::class.java
                ).invoke(wm, displayId, Surface.ROTATION_0, "MayLauncher")
            }.isSuccess

            // Android 10-13 (API 29-33): freezeDisplayRotation(displayId, ROTATION_0)
            if (!frozeWithCaller) {
                runCatching {
                    wmClass.getMethod(
                        "freezeDisplayRotation",
                        Int::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType
                    ).invoke(wm, displayId, Surface.ROTATION_0)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "lockDisplayRotation($displayId) failed: ${e.message}")
        }
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun unlockDisplayRotation(displayId: Int) {
        try {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val wm = wmgClass.getMethod("getWindowManagerService").invoke(null) ?: return
            val wmClass = wm.javaClass
            runCatching {
                wmClass.getMethod("setFixedToUserRotation", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                    .invoke(wm, displayId, 0)
            }
            runCatching {
                wmClass.getMethod("setIgnoreOrientationRequest", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
                    .invoke(wm, displayId, false)
            }
            val thawed3 = runCatching {
                wmClass.getMethod("thawDisplayRotation", Int::class.javaPrimitiveType, String::class.java)
                    .invoke(wm, displayId, "MayLauncher")
            }.isSuccess
            if (!thawed3) {
                runCatching {
                    wmClass.getMethod("thawDisplayRotation", Int::class.javaPrimitiveType)
                        .invoke(wm, displayId)
                }
            }
        } catch (_: Exception) {
        }
    }

    /**
     * Safety net for Android 9 head units (or OEM ROMs that ignore IWindowManager rotation lock):
     * if display.rotation still becomes ROTATION_90 or ROTATION_270, counter-rotate the TextureView
     * and invert touch points so fullscreen video stays upright and clickable.
     */
    private fun applyCounterRotationIfNeeded(rotation: Int) {
        val w = textureView.width.toFloat()
        val h = textureView.height.toFloat()
        if (w <= 0f || h <= 0f || rotation == Surface.ROTATION_0) {
            resetTextureTransform()
            return
        }
        val degrees = when (rotation) {
            Surface.ROTATION_90 -> -90f
            Surface.ROTATION_270 -> 90f
            Surface.ROTATION_180 -> 180f
            else -> 0f
        }
        val m = Matrix()
        m.postTranslate(-w / 2f, -h / 2f)
        m.postRotate(degrees)
        if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
            val scale = min(w / h, h / w)
            m.postScale(scale, scale)
        }
        m.postTranslate(w / 2f, h / 2f)
        textureView.setTransform(m)

        val inv = Matrix()
        inverseTouchMatrix = if (m.invert(inv)) inv else null
    }

    private fun resetTextureTransform() {
        inverseTouchMatrix = null
        textureView.setTransform(Matrix())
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
            if (lockOrientationEnabled) {
                lockDisplayRotation(vd.display.displayId)
            }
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

    private fun forwardTouchEvent(event: MotionEvent, displayId: Int) {
        val count = event.pointerCount.coerceAtLeast(1)
        val props = Array(count) { i ->
            MotionEvent.PointerProperties().also { event.getPointerProperties(i, it) }
        }
        val inv = inverseTouchMatrix
        val pt = FloatArray(2)
        val coords = Array(count) { i ->
            MotionEvent.PointerCoords().also {
                event.getPointerCoords(i, it)
                if (inv != null) {
                    pt[0] = event.getX(i)
                    pt[1] = event.getY(i)
                    inv.mapPoints(pt)
                    it.x = pt[0]
                    it.y = pt[1]
                } else {
                    it.x = event.getX(i)
                    it.y = event.getY(i)
                }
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
