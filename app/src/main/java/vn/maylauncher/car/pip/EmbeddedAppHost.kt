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
import java.lang.reflect.Method
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Chạy một ứng dụng thật trong VirtualDisplay, vẽ ra TextureView.
 *
 * Ba hệ toạ độ:
 *  - view:    kích thước TextureView trên màn hình
 *  - buffer:  kích thước VirtualDisplay (= view * renderScale)
 *  - logical: kích thước app nhìn thấy (= buffer, hoặc buffer đảo chiều khi app xoay màn)
 *
 * VirtualDisplay được tạo KHÔNG kèm cờ ROTATES_WITH_CONTENT, nên khi app xoay màn hệ thống tự
 * giữ hình thẳng và thêm viền đen. Vì vậy không được xoay TextureView lần nữa;
 * chỉ cần quy đổi toạ độ chạm qua phần viền đó.
 */
class EmbeddedAppHost(
    private val context: Context,
    private val slotIndex: Int,
    private val textureView: TextureView,
    private val onStatusChanged: (String) -> Unit
) {
    private val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val inputManager = context.getSystemService(Context.INPUT_SERVICE) as InputManager
    private val handler = Handler(Looper.getMainLooper())

    private var virtualDisplay: VirtualDisplay? = null
    private var outputSurface: Surface? = null
    private var inputForwarder: Any? = null

    private var currentPackage: String? = null
    private var launchedPackage: String? = null
    private var requestedDpi = 240
    private var renderScale = 1f
    private var bufferW = 0
    private var bufferH = 0
    private var bufferDpi = 0
    private var lastRotation = Surface.ROTATION_0
    private var dragging = false
    private var suspended = false
    private var lockOrientation = true

    private val contentMatrix = Matrix()
    private val touchMatrix = Matrix()
    private val point = FloatArray(2)
    private var pointerProps = arrayOf<MotionEvent.PointerProperties>()
    private var pointerCoords = arrayOf<MotionEvent.PointerCoords>()

    val isSystemCapable: Boolean = Process.myUid() == Process.SYSTEM_UID

    private val resizeRunnable = Runnable { applyViewSize(force = false) }
    private val launchRunnable = Runnable { currentPackage?.let { launchIntoDisplay(it) } }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            val display = virtualDisplay?.display ?: return
            if (display.displayId != displayId) return
            val rotation = display.rotation
            if (rotation == lastRotation) return
            lastRotation = rotation
            if (rotation != Surface.ROTATION_0 && lockOrientation) lockDisplayRotation(displayId)
            updateViewportTransform()
        }
    }

    init {
        displayManager.registerDisplayListener(displayListener, handler)

        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                if (currentPackage == null || !isSystemCapable) return
                createDisplay(st, width, height)
                scheduleLaunch(180L)
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                if (virtualDisplay != null && bufferW > 0) {
                    // TextureView vừa tự đổi buffer theo view; trả lại đúng cỡ VirtualDisplay
                    // để hình chỉ co giãn, không bị cắt, cho tới khi đổi cỡ thật.
                    st.setDefaultBufferSize(bufferW, bufferH)
                    updateViewportTransform()
                }
                if (!dragging) scheduleResize()
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                releaseDisplay()
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }

        attachTouch()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachTouch() {
        textureView.setOnTouchListener { _, event ->
            val display = virtualDisplay?.display
            if (display == null || !isSystemCapable) {
                false
            } else {
                forwardTouch(event, display.displayId)
                true
            }
        }
    }

    // ---------------------------------------------------------------- API cho launcher

    fun isRunning(packageName: String): Boolean =
        virtualDisplay != null && launchedPackage == packageName

    fun embedPackage(packageName: String, dpi: Int, delayMs: Long = 140L): Boolean {
        currentPackage = packageName
        requestedDpi = dpi
        if (!isSystemCapable) return launchFallback(packageName)

        textureView.visibility = View.VISIBLE
        val st = textureView.surfaceTexture
        if (textureView.isAvailable && st != null && textureView.width > 0 && textureView.height > 0) {
            if (virtualDisplay == null) {
                createDisplay(st, textureView.width, textureView.height)
            } else {
                applyViewSize(force = false)
            }
            scheduleLaunch(delayMs)
        }
        // Chưa có surface: onSurfaceTextureAvailable sẽ mở app.
        return true
    }

    fun setOrientationLock(enabled: Boolean) {
        if (lockOrientation == enabled) return
        lockOrientation = enabled
        val id = virtualDisplay?.display?.displayId ?: return
        if (enabled) lockDisplayRotation(id) else unlockDisplayRotation(id)
    }

    fun setDragging(value: Boolean) {
        if (dragging == value) return
        dragging = value
        if (value) handler.removeCallbacks(resizeRunnable) else scheduleResize()
    }

    fun syncSize() {
        if (!dragging) scheduleResize()
    }

    fun updateDpi(newDpi: Int) {
        requestedDpi = newDpi
        applyViewSize(force = false)
    }

    fun setRenderScale(scale: Float) {
        val value = scale.coerceIn(0.5f, 1f)
        if (abs(value - renderScale) < 0.01f) return
        renderScale = value
        applyViewSize(force = false)
    }

    /** Ngừng dựng hình khi launcher bị che hoàn toàn. App trong ô có thể bị hệ thống tạm dừng. */
    fun setSuspended(value: Boolean) {
        if (suspended == value) return
        suspended = value
        runCatching { virtualDisplay?.surface = if (value) null else outputSurface }
    }

    fun sendBackKey() {
        val display = virtualDisplay?.display ?: return
        if (!isSystemCapable) return
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.P) {
            // Android 9 chỉ có một cửa sổ nhận phím: đưa app trong ô lên trước rồi mới gửi Back.
            currentPackage?.let { launchIntoDisplay(it) }
            handler.postDelayed({ injectBack(display.displayId) }, 160L)
        } else {
            injectBack(display.displayId)
        }
    }

    /** Đưa app ra màn hình chính của xe (rời khỏi ô). */
    fun openOnMainScreen() {
        val pkg = currentPackage ?: return
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        launchedPackage = null
        runCatching { context.startActivity(intent) }
    }

    fun clearSlot() {
        currentPackage = null
        release()
        textureView.visibility = View.GONE
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        releaseDisplay()
    }

    fun destroy() {
        release()
        runCatching { displayManager.unregisterDisplayListener(displayListener) }
    }

    // ---------------------------------------------------------------- VirtualDisplay

    private fun scheduleResize() {
        handler.removeCallbacks(resizeRunnable)
        handler.postDelayed(resizeRunnable, RESIZE_DEBOUNCE_MS)
    }

    private fun scheduleLaunch(delayMs: Long) {
        handler.removeCallbacks(launchRunnable)
        handler.postDelayed(launchRunnable, delayMs)
    }

    private fun scaled(px: Int): Int = ((px * renderScale).roundToInt() and 1.inv()).coerceAtLeast(2)

    private fun scaledDpi(): Int = (requestedDpi * renderScale).roundToInt().coerceAtLeast(80)

    private fun applyViewSize(force: Boolean) {
        val st = textureView.surfaceTexture ?: return
        if (!textureView.isAvailable || textureView.width <= 0 || textureView.height <= 0) return
        val vd = virtualDisplay
        if (vd == null) {
            if (currentPackage != null && isSystemCapable) {
                createDisplay(st, textureView.width, textureView.height)
                scheduleLaunch(160L)
            }
            return
        }
        val w = scaled(textureView.width)
        val h = scaled(textureView.height)
        val dpi = scaledDpi()
        if (!force && w == bufferW && h == bufferH && dpi == bufferDpi) {
            updateViewportTransform()
            return
        }
        try {
            // Đổi cỡ tại chỗ: app nhận cấu hình mới và chạy tiếp, không bị mở lại.
            st.setDefaultBufferSize(w, h)
            vd.resize(w, h, dpi)
            bufferW = w
            bufferH = h
            bufferDpi = dpi
            updateViewportTransform()
        } catch (e: Exception) {
            Log.w(TAG, "Slot $slotIndex resize failed, recreating: ${e.message}")
            createDisplay(st, textureView.width, textureView.height)
            scheduleLaunch(160L)
        }
    }

    private fun createDisplay(st: SurfaceTexture, viewW: Int, viewH: Int) {
        releaseDisplay()
        if (viewW <= 0 || viewH <= 0) return
        val w = scaled(viewW)
        val h = scaled(viewH)
        val dpi = scaledDpi()
        st.setDefaultBufferSize(w, h)
        val surface = Surface(st)
        outputSurface = surface

        val baseFlags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            FLAG_SUPPORTS_TOUCH or
            FLAG_DESTROY_CONTENT_ON_REMOVAL
        val flags = if (Build.VERSION.SDK_INT >= 30) baseFlags or FLAG_TRUSTED else baseFlags
        val target = if (suspended) null else surface

        val vd = tryCreate(w, h, dpi, target, flags)
            ?: if (flags != baseFlags) tryCreate(w, h, dpi, target, baseFlags) else null
        if (vd == null) {
            releaseDisplay()
            onStatusChanged("PiP $slotIndex: không tạo được màn ảo")
            return
        }
        virtualDisplay = vd
        bufferW = w
        bufferH = h
        bufferDpi = dpi
        lastRotation = vd.display.rotation
        if (lockOrientation) lockDisplayRotation(vd.display.displayId)
        updateViewportTransform()
    }

    private fun tryCreate(w: Int, h: Int, dpi: Int, surface: Surface?, flags: Int): VirtualDisplay? =
        try {
            displayManager.createVirtualDisplay("MayLauncherPiP_$slotIndex", w, h, dpi, surface, flags)
        } catch (e: Exception) {
            Log.w(TAG, "Slot $slotIndex createVirtualDisplay(flags=$flags) failed: ${e.message}")
            null
        }

    private fun releaseDisplay() {
        handler.removeCallbacks(resizeRunnable)
        handler.removeCallbacks(launchRunnable)
        runCatching { virtualDisplay?.release() }
        runCatching { outputSurface?.release() }
        virtualDisplay = null
        outputSurface = null
        inputForwarder = null
        launchedPackage = null
        bufferW = 0
        bufferH = 0
        bufferDpi = 0
        lastRotation = Surface.ROTATION_0
    }

    /** Vừa khít buffer vào view (giữ tỉ lệ) và dựng ma trận đổi điểm chạm view -> logical. */
    private fun updateViewportTransform() {
        val vw = textureView.width.toFloat()
        val vh = textureView.height.toFloat()
        val bw = bufferW.toFloat()
        val bh = bufferH.toFloat()
        if (vw <= 0f || vh <= 0f || bw <= 0f || bh <= 0f) return

        var sx = vw / bw
        var sy = vh / bh
        // Lệch vài pixel do làm tròn thì kéo khít; lệch nhiều (đang kéo) thì giữ tỉ lệ.
        if (abs(sx / sy - 1f) > 0.02f) {
            val fit = min(sx, sy)
            sx = fit
            sy = fit
        }
        val left = (vw - bw * sx) / 2f
        val top = (vh - bh * sy) / 2f
        contentMatrix.setScale(bw * sx / vw, bh * sy / vh)
        contentMatrix.postTranslate(left, top)
        textureView.setTransform(contentMatrix)

        touchMatrix.setTranslate(-left, -top)
        touchMatrix.postScale(1f / sx, 1f / sy)
        if (lastRotation == Surface.ROTATION_90 || lastRotation == Surface.ROTATION_270) {
            // logical = buffer đảo chiều, hệ thống đặt giữa và thêm viền đen
            val s = min(bw / bh, bh / bw)
            touchMatrix.postTranslate(-(bw - bh * s) / 2f, -(bh - bw * s) / 2f)
            touchMatrix.postScale(1f / s, 1f / s)
        }
    }

    // ---------------------------------------------------------------- Mở app

    private fun launchIntoDisplay(packageName: String): Boolean {
        val display = virtualDisplay?.display ?: return false
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        // Không dùng MULTIPLE_TASK: tránh sinh thêm bản sao của app gây tốn RAM và mất video đang phát.
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        return try {
            val options = ActivityOptions.makeBasic()
            options.launchDisplayId = display.displayId
            context.startActivity(intent, options.toBundle())
            launchedPackage = packageName
            true
        } catch (e: Exception) {
            Log.e(TAG, "Slot $slotIndex launch failed for $packageName", e)
            onStatusChanged("PiP $slotIndex không nhúng được: ${e.message}")
            false
        }
    }

    private fun launchFallback(packageName: String): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val loc = IntArray(2)
        textureView.getLocationOnScreen(loc)
        val options = ActivityOptions.makeBasic()
        options.launchBounds = Rect(
            loc[0], loc[1],
            loc[0] + textureView.width.coerceAtLeast(600),
            loc[1] + textureView.height.coerceAtLeast(450)
        )
        val opened = runCatching { context.startActivity(intent, options.toBundle()) }.isSuccess ||
            runCatching { context.startActivity(intent) }.isSuccess
        if (opened) onStatusChanged("Bản Standard: ứng dụng mở ngoài khung")
        return opened
    }

    // ---------------------------------------------------------------- Cảm ứng & phím

    private fun forwardTouch(event: MotionEvent, displayId: Int) {
        val count = event.pointerCount
        if (pointerProps.size < count) {
            pointerProps = Array(count) { MotionEvent.PointerProperties() }
            pointerCoords = Array(count) { MotionEvent.PointerCoords() }
        }
        for (i in 0 until count) {
            event.getPointerProperties(i, pointerProps[i])
            event.getPointerCoords(i, pointerCoords[i])
            point[0] = event.getX(i)
            point[1] = event.getY(i)
            touchMatrix.mapPoints(point)
            pointerCoords[i].x = point[0]
            pointerCoords[i].y = point[1]
        }
        val copy = MotionEvent.obtain(
            event.downTime, event.eventTime, event.action, count,
            pointerProps, pointerCoords,
            event.metaState, event.buttonState, 1f, 1f,
            event.deviceId, event.edgeFlags, InputDevice.SOURCE_TOUCHSCREEN, 0
        )
        inject(copy, displayId)
        copy.recycle()
    }

    private fun injectBack(displayId: Int) {
        val now = SystemClock.uptimeMillis()
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            inject(
                KeyEvent(
                    now, now, action, KeyEvent.KEYCODE_BACK, 0, 0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD
                ),
                displayId
            )
        }
    }

    private fun inject(event: InputEvent, displayId: Int) {
        try {
            if (Build.VERSION.SDK_INT == Build.VERSION_CODES.P) {
                // Android 9 chưa có InputEvent.setDisplayId()
                val forwarder = inputForwarder
                    ?: createForwarder?.invoke(inputManager, displayId)?.also { inputForwarder = it }
                if (forwarder != null) forwardEvent?.invoke(forwarder, event)
            } else {
                setDisplayId?.invoke(event, displayId)
                injectInputEvent?.invoke(inputManager, event, 0)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Slot $slotIndex inject failed: ${e.message}")
        }
    }

    // ---------------------------------------------------------------- Khoá xoay (Android 10+)

    private fun lockDisplayRotation(displayId: Int) {
        if (Build.VERSION.SDK_INT < 29 || !isSystemCapable) return
        callWm("setFixedToUserRotation", INT, INT)(arrayOf(displayId, 2))
        callWm("setIgnoreOrientationRequest", INT, BOOL)(arrayOf(displayId, true))
        if (!callWm("freezeDisplayRotation", INT, INT, STR)(arrayOf(displayId, Surface.ROTATION_0, "MayLauncher"))) {
            callWm("freezeDisplayRotation", INT, INT)(arrayOf(displayId, Surface.ROTATION_0))
        }
    }

    private fun unlockDisplayRotation(displayId: Int) {
        if (Build.VERSION.SDK_INT < 29 || !isSystemCapable) return
        callWm("setFixedToUserRotation", INT, INT)(arrayOf(displayId, 0))
        callWm("setIgnoreOrientationRequest", INT, BOOL)(arrayOf(displayId, false))
        if (!callWm("thawDisplayRotation", INT, STR)(arrayOf(displayId, "MayLauncher"))) {
            callWm("thawDisplayRotation", INT)(arrayOf(displayId))
        }
    }

    private fun callWm(name: String, vararg types: Class<*>): (Array<Any>) -> Boolean = { args ->
        val service = windowManagerService
        service != null && runCatching {
            service.javaClass.getMethod(name, *types).invoke(service, *args)
        }.isSuccess
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi", "BlockedPrivateApi")
    companion object {
        private const val TAG = "EmbeddedAppHost"
        private const val RESIZE_DEBOUNCE_MS = 110L
        private const val FLAG_SUPPORTS_TOUCH = 1 shl 6
        private const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        private const val FLAG_TRUSTED = 1 shl 10

        private val INT: Class<*> = Integer.TYPE
        private val BOOL: Class<*> = java.lang.Boolean.TYPE
        private val STR: Class<*> = String::class.java

        // Tra cứu reflection một lần, không lặp lại theo từng sự kiện chạm.
        private val setDisplayId: Method? by lazy {
            runCatching { InputEvent::class.java.getMethod("setDisplayId", INT) }.getOrNull()
        }
        private val injectInputEvent: Method? by lazy {
            runCatching {
                InputManager::class.java.getMethod("injectInputEvent", InputEvent::class.java, INT)
            }.getOrNull()
        }
        private val createForwarder: Method? by lazy {
            runCatching { InputManager::class.java.getMethod("createInputForwarder", INT) }.getOrNull()
        }
        private val forwardEvent: Method? by lazy {
            runCatching {
                Class.forName("android.app.IInputForwarder").getMethod("forwardEvent", InputEvent::class.java)
            }.getOrNull()
        }
        private val windowManagerService: Any? by lazy {
            runCatching {
                Class.forName("android.view.WindowManagerGlobal")
                    .getMethod("getWindowManagerService").invoke(null)
            }.getOrNull()
        }
    }
}
