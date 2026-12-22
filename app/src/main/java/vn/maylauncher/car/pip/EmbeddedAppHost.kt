package vn.maylauncher.car.pip

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.input.InputManager
import android.media.ImageReader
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
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import java.lang.reflect.Method
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Chạy một ứng dụng thật trong VirtualDisplay, hiện ra SurfaceView.
 *
 * SurfaceView được hệ thống ghép thẳng lên màn hình: video chạy trong khung không bắt launcher
 * vẽ lại như TextureView. Đây là khác biệt lớn nhất về độ mượt trên máy yếu.
 *
 * Ba hệ toạ độ:
 *  - view:    kích thước SurfaceView trên màn hình
 *  - buffer:  kích thước VirtualDisplay (= view * renderScale), hệ thống tự kéo cho vừa view
 *  - logical: kích thước app nhìn thấy (= buffer, hoặc buffer đảo chiều khi app xoay màn)
 *
 * VirtualDisplay được tạo KHÔNG kèm cờ ROTATES_WITH_CONTENT, nên khi app xoay màn hệ thống tự
 * giữ hình thẳng và thêm viền đen; chỉ cần quy đổi toạ độ chạm qua phần viền đó.
 */
class EmbeddedAppHost(
    private val context: Context,
    private val slotIndex: Int,
    private val surfaceView: SurfaceView,
    private val isForceResizeActive: () -> Boolean,
    private val onNeedsForceResize: () -> Unit,
    private val onStatusChanged: (String) -> Unit
) {
    private val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val inputManager = context.getSystemService(Context.INPUT_SERVICE) as InputManager
    private val handler = Handler(Looper.getMainLooper())

    private var virtualDisplay: VirtualDisplay? = null
    private var viewSurface: Surface? = null
    private var hiddenReader: ImageReader? = null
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
    private var lockOrientation = true

    private val touchMatrix = Matrix()
    private val point = FloatArray(2)
    private var pointerProps = arrayOf<MotionEvent.PointerProperties>()
    private var pointerCoords = arrayOf<MotionEvent.PointerCoords>()

    val isSystemCapable: Boolean = Process.myUid() == Process.SYSTEM_UID

    /** Bật: app trong khung tạm dừng khi launcher bị che. Tắt: nhạc/video vẫn chạy nền. */
    var pauseWhenHidden = false

    var autoFit = true
        set(value) {
            if (field == value) return
            field = value
            applyViewSize()
        }

    private val resizeRunnable = Runnable { applyViewSize() }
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
            updateTouchMatrix()
        }
    }

    init {
        displayManager.registerDisplayListener(displayListener, handler)

        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                viewSurface = holder.surface
                runCatching { virtualDisplay?.surface = holder.surface }
                closeHiddenReader()
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                if (virtualDisplay != null) {
                    commitSize(width, height)
                } else if (currentPackage != null && isSystemCapable) {
                    createDisplay()
                    scheduleLaunch(180L)
                }
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                viewSurface = null
                runCatching { virtualDisplay?.surface = if (pauseWhenHidden) null else hiddenSurface() }
            }
        })
        surfaceView.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                updateTouchMatrix()
                if (!dragging) scheduleResize()
            }
        }

        attachTouch()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachTouch() {
        surfaceView.setOnTouchListener { _, event ->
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

        surfaceView.visibility = View.VISIBLE
        if (viewSurface != null && surfaceView.width > 0 && surfaceView.height > 0) {
            if (virtualDisplay == null) createDisplay() else applyViewSize()
            scheduleLaunch(delayMs)
        }
        // Chưa có surface: surfaceChanged sẽ mở app.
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
        applyViewSize()
    }

    fun setRenderScale(scale: Float) {
        val value = scale.coerceIn(0.5f, 1f)
        if (abs(value - renderScale) < 0.01f) return
        renderScale = value
        applyViewSize()
    }

    /** Ẩn hình khi mở màn phụ; app vẫn chạy trừ khi người dùng chọn tạm dừng. */
    fun setHidden(hidden: Boolean) {
        if (currentPackage == null || !isSystemCapable) return
        surfaceView.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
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
        surfaceView.visibility = View.GONE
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

    /** Khung hẹp hơn [MIN_SHORT_DP] thì giảm DPI theo từng nấc 20 để app tự bày lại vừa khung. */
    private fun fittedDpi(): Int {
        val short = min(surfaceView.width, surfaceView.height)
        if (!autoFit || short <= 0 || short * 160 / requestedDpi >= MIN_SHORT_DP) return requestedDpi
        return (short * 160 / MIN_SHORT_DP / 20 * 20).coerceIn(min(120, requestedDpi), requestedDpi)
    }

    private fun scaledDpi(): Int = (fittedDpi() * renderScale).roundToInt().coerceAtLeast(80)

    private fun applyViewSize() {
        if (surfaceView.width <= 0 || surfaceView.height <= 0) return
        val vd = virtualDisplay
        if (vd == null) {
            if (currentPackage != null && isSystemCapable && viewSurface != null) {
                createDisplay()
                scheduleLaunch(160L)
            }
            return
        }
        val w = scaled(surfaceView.width)
        val h = scaled(surfaceView.height)
        if (w == bufferW && h == bufferH) {
            commitSize(w, h) // chỉ đổi DPI (nếu có)
        } else {
            // Buffer đổi cỡ trước, surfaceChanged() sẽ đổi cỡ màn ảo theo: app chạy tiếp, không bị mở lại
            surfaceView.holder.setFixedSize(w, h)
            if (viewSurface == null) commitSize(w, h)
        }
    }

    private fun commitSize(w: Int, h: Int) {
        val vd = virtualDisplay ?: return
        val dpi = scaledDpi()
        if (w != bufferW || h != bufferH || dpi != bufferDpi) {
            runCatching { vd.resize(w, h, dpi) }
                .onFailure { Log.w(TAG, "Slot $slotIndex resize failed: ${it.message}") }
            bufferW = w
            bufferH = h
            bufferDpi = dpi
        }
        updateTouchMatrix()
    }

    private fun createDisplay() {
        releaseDisplay()
        val surface = viewSurface ?: return
        if (surfaceView.width <= 0 || surfaceView.height <= 0) return
        val w = scaled(surfaceView.width)
        val h = scaled(surfaceView.height)
        val dpi = scaledDpi()
        surfaceView.holder.setFixedSize(w, h)

        val baseFlags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            FLAG_SUPPORTS_TOUCH or
            FLAG_DESTROY_CONTENT_ON_REMOVAL
        val flags = if (Build.VERSION.SDK_INT >= 30) baseFlags or FLAG_TRUSTED else baseFlags

        val vd = tryCreate(w, h, dpi, surface, flags)
            ?: if (flags != baseFlags) tryCreate(w, h, dpi, surface, baseFlags) else null
        if (vd == null) {
            onStatusChanged("Không tạo được màn ảo")
            return
        }
        virtualDisplay = vd
        bufferW = w
        bufferH = h
        bufferDpi = dpi
        lastRotation = vd.display.rotation
        if (lockOrientation) lockDisplayRotation(vd.display.displayId)
        updateTouchMatrix()
    }

    /** Nơi nhận hình tạm khi launcher bị che, để app trong khung không bị coi là tắt màn. */
    private fun hiddenSurface(): Surface? {
        hiddenReader?.let { return it.surface }
        if (bufferW <= 0 || bufferH <= 0) return null
        return runCatching {
            val reader = ImageReader.newInstance(bufferW, bufferH, PixelFormat.RGBA_8888, 2)
            reader.setOnImageAvailableListener({ r -> runCatching { r.acquireLatestImage()?.close() } }, handler)
            hiddenReader = reader
            reader.surface
        }.getOrNull()
    }

    private fun closeHiddenReader() {
        hiddenReader?.close()
        hiddenReader = null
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
        closeHiddenReader()
        virtualDisplay = null
        inputForwarder = null
        launchedPackage = null
        bufferW = 0
        bufferH = 0
        bufferDpi = 0
        lastRotation = Surface.ROTATION_0
    }

    /** Ma trận đổi điểm chạm view -> logical. */
    private fun updateTouchMatrix() {
        val vw = surfaceView.width.toFloat()
        val vh = surfaceView.height.toFloat()
        val bw = bufferW.toFloat()
        val bh = bufferH.toFloat()
        if (vw <= 0f || vh <= 0f || bw <= 0f || bh <= 0f) return
        touchMatrix.setScale(bw / vw, bh / vh)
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
        val blocked = blockReason(intent)
        if (blocked != null) {
            releaseDisplay() // để lần chọn app sau tạo lại từ đầu
            onStatusChanged(blocked)
            return false
        }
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

    /**
     * Android 9 đẩy app không hỗ trợ co giãn ra màn chính ("App does not support launch on secondary displays")
     * thay vì mở trong khung. Biết trước thì báo ngay trong khung, không để app nhảy ra che launcher.
     */
    private fun blockReason(intent: Intent): String? {
        if (Build.VERSION.SDK_INT != Build.VERSION_CODES.P) return null
        val pm = context.packageManager
        if (!pm.hasSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS)) {
            return "ROM này không cho chạy ứng dụng trong khung"
        }
        if (isForceResizeActive()) return null
        val component = intent.component ?: return null
        val resizable = runCatching {
            val info = pm.getActivityInfo(component, 0)
            val mode = ActivityInfo::class.java.getField("resizeMode").getInt(info)
            ActivityInfo::class.java.getMethod("isResizeableMode", INT).invoke(null, mode) as Boolean
        }.getOrDefault(true)
        if (resizable) return null
        onNeedsForceResize()
        return "Ứng dụng này cần bật chế độ ép co giãn"
    }

    private fun launchFallback(packageName: String): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val loc = IntArray(2)
        surfaceView.getLocationOnScreen(loc)
        val options = ActivityOptions.makeBasic()
        options.launchBounds = Rect(
            loc[0], loc[1],
            loc[0] + surfaceView.width.coerceAtLeast(600),
            loc[1] + surfaceView.height.coerceAtLeast(450)
        )
        val opened = runCatching { context.startActivity(intent, options.toBundle()) }.isSuccess ||
            runCatching { context.startActivity(intent) }.isSuccess
        if (opened) onStatusChanged("Ứng dụng đang mở ngoài khung")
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
        private const val MIN_SHORT_DP = 360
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
