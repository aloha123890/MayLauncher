package vn.maylauncher.car.telemetry

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import com.hoho.android.usbserial.util.SerialInputOutputManager

/**
 * Đọc đầu thu áp suất lốp cắm USB loại phổ biến (chip CH340, 19200 8N1).
 * Gói 8 byte: 55 AA 08 [bánh] [áp suất] [nhiệt độ] [trạng thái] [xor 7 byte đầu]
 * Bánh: 00 trước trái, 01 trước phải, 10 sau trái, 11 sau phải. Áp suất x 3.44 kPa, nhiệt độ - 50 độ C.
 */
class TpmsHub(private val app: Context) {

    class Tire(val kpa: Float, val celsius: Int, val status: Int) {
        val warning: Boolean
            get() = (status and LEAK) != 0 || kpa < LOW_KPA || kpa > HIGH_KPA || celsius > HOT_C
    }

    /** Thứ tự: trước trái, trước phải, sau trái, sau phải. */
    val tires = arrayOfNulls<Tire>(4)
    var status = "Chưa cắm đầu thu"
        private set
    var lastBytes = ""
        private set
    val listeners = LinkedHashSet<() -> Unit>()

    private val usb = app.getSystemService(Context.USB_SERVICE) as UsbManager
    private val main = Handler(Looper.getMainLooper())
    private var port: UsbSerialPort? = null
    private var io: SerialInputOutputManager? = null
    private var running = false
    private val buffer = ArrayDeque<Int>()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> main.postDelayed({ connect() }, 600L)
                UsbManager.ACTION_USB_DEVICE_DETACHED -> if (find() == null) {
                    disconnect()
                    tires.fill(null)
                    publish("Chưa cắm đầu thu")
                }
                ACTION_PERMISSION -> connect(ask = false)
            }
        }
    }

    fun start() {
        if (running) return
        running = true
        app.registerReceiver(receiver, IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(ACTION_PERMISSION)
        })
        connect()
    }

    fun stop() {
        if (!running) return
        running = false
        runCatching { app.unregisterReceiver(receiver) }
        main.removeCallbacksAndMessages(null)
        disconnect()
    }

    /** Chỉ nhận chip của đầu thu, không đụng vào modem hay hộp CAN cũng nối qua USB. */
    private fun find(): UsbDevice? = runCatching {
        usb.deviceList.values.firstOrNull { it.vendorId == 0x1A86 && it.productId == 0x7523 }
    }.getOrNull()

    private fun connect(ask: Boolean = true) {
        if (!running || port != null) return
        val device = find()
        if (device == null) {
            publish("Chưa cắm đầu thu")
            return
        }
        if (!usb.hasPermission(device)) {
            publish("Cần quyền đọc USB")
            if (ask) {
                val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                val intent = Intent(ACTION_PERMISSION).setPackage(app.packageName)
                runCatching { usb.requestPermission(device, PendingIntent.getBroadcast(app, 0, intent, flags)) }
            }
            return
        }
        try {
            val driver = UsbSerialProber.getDefaultProber().probeDevice(device) ?: return
            val connection = usb.openDevice(device) ?: return
            val opened = driver.ports[0]
            port = opened
            opened.open(connection)
            opened.setParameters(19200, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            val manager = SerialInputOutputManager(opened, object : SerialInputOutputManager.Listener {
                override fun onNewData(data: ByteArray) {
                    main.post { feed(data) }
                }

                override fun onRunError(e: Exception) {
                    main.post {
                        disconnect()
                        if (running) main.postDelayed({ connect(ask = false) }, 3000L)
                    }
                }
            })
            io = manager
            manager.start()
            publish("Đang chờ cảm biến")
        } catch (e: Exception) {
            disconnect()
            publish("Đầu thu đang được app khác dùng")
        }
    }

    private fun disconnect() {
        runCatching { io?.stop() }
        runCatching { port?.close() }
        io = null
        port = null
        buffer.clear()
    }

    private fun feed(data: ByteArray) {
        lastBytes = (lastBytes + data.joinToString("") { "%02X ".format(it.toInt() and 0xFF) }).takeLast(24 * 12)
        for (b in data) buffer.addLast(b.toInt() and 0xFF)
        var changed = false
        while (buffer.size >= 8) {
            if (buffer[0] != 0x55 || buffer[1] != 0xAA) {
                buffer.removeFirst()
                continue
            }
            val length = buffer[2]
            if (length < 4 || length > 32) {
                buffer.removeFirst()
                continue
            }
            if (buffer.size < length) break
            val frame = IntArray(length) { buffer[it] }
            var sum = 0
            for (i in 0 until length - 1) sum = sum.xor(frame[i])
            if (sum != frame[length - 1]) {
                buffer.removeFirst()
                continue
            }
            repeat(length) { buffer.removeFirst() }
            if (length == 8 && accept(frame)) changed = true
        }
        if (changed) publish("")
    }

    private fun accept(f: IntArray): Boolean {
        val index = when (f[3]) {
            0x00 -> 0
            0x01 -> 1
            0x10 -> 2
            0x11 -> 3
            else -> return false // 05 là bánh dự phòng
        }
        val next = if (f[4] == 0 && f[5] == 0) null else Tire(f[4] * 3.44f, f[5] - 50, f[6])
        val old = tires[index]
        if (old != null && next != null && old.kpa == next.kpa && old.celsius == next.celsius && old.status == next.status) return false
        tires[index] = next
        return true
    }

    private fun publish(text: String) {
        status = text
        listeners.toList().forEach { it() }
    }

    companion object {
        private const val ACTION_PERMISSION = "vn.maylauncher.car.USB_PERMISSION"
        private const val LEAK = 0x08
        private const val LOW_KPA = 190f
        private const val HIGH_KPA = 320f
        private const val HOT_C = 75
    }
}
