package vn.maylauncher.car.ui

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.net.wifi.ScanResult
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Process

/** Phần làm việc với Wi-Fi: tìm mạng, kết nối. Không giữ lại mật khẩu, chỉ chuyển cho hệ thống. */
@Suppress("DEPRECATION")
class WifiPicker(private val app: Context, private val wifi: WifiManager?) {

    class Network(
        val ssid: String, val level: Int, val secured: Boolean, val simple: Boolean,
        val saved: Boolean, val connected: Boolean
    )

    private var pendingId = -1

    /** Từ Android 10 chỉ app hệ thống được tự kết nối mạng thay người dùng. */
    val canConnect: Boolean
        get() = Process.myUid() == Process.SYSTEM_UID || Build.VERSION.SDK_INT < 29

    fun scan() {
        runCatching { wifi?.startScan() }
    }

    fun isLocationOn(): Boolean = runCatching {
        (app.getSystemService(Context.LOCATION_SERVICE) as LocationManager).isLocationEnabled
    }.getOrDefault(true)

    fun networks(): List<Network> {
        val current = currentSsid()
        val saved = savedConfigs().mapNotNull { it.SSID?.trim('"') }.toSet()
        val results: List<ScanResult> = runCatching { wifi?.scanResults }.getOrNull().orEmpty()
        return results.filter { !it.SSID.isNullOrBlank() }
            .groupBy { it.SSID }
            .map { (ssid, points) ->
                val best = points.maxByOrNull { it.level } ?: points.first()
                val caps = best.capabilities.orEmpty()
                val secured = listOf("WPA", "WEP", "SAE", "EAP").any { caps.contains(it) }
                Network(
                    ssid, WifiManager.calculateSignalLevel(best.level, 4), secured,
                    simple = !secured || caps.contains("PSK"),
                    saved = ssid in saved, connected = ssid == current
                )
            }
            .sortedWith(compareByDescending<Network> { it.connected }.thenByDescending { it.saved }.thenByDescending { it.level })
    }

    fun currentSsid(): String? = runCatching {
        wifi?.connectionInfo?.takeIf { it.networkId != -1 }?.ssid?.trim('"')
    }.getOrNull()

    fun connectSaved(ssid: String): Boolean {
        val id = savedConfigs().firstOrNull { it.SSID?.trim('"') == ssid }?.networkId ?: return false
        pendingId = -1
        return enable(id)
    }

    fun connectNew(ssid: String, password: String?): Boolean {
        val config = WifiConfiguration()
        config.SSID = "\"" + ssid + "\""
        if (password == null) {
            config.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
        } else {
            config.preSharedKey = "\"" + password + "\""
        }
        val id = runCatching { wifi?.addNetwork(config) ?: -1 }.getOrDefault(-1)
        if (id == -1) return false
        pendingId = id
        return enable(id)
    }

    /** Sai mật khẩu: bỏ mạng vừa thêm để lần sau hỏi lại. */
    fun dropPending(): Boolean {
        if (pendingId == -1) return false
        runCatching { wifi?.removeNetwork(pendingId) }
        pendingId = -1
        return true
    }

    fun forget(ssid: String): Boolean {
        val id = savedConfigs().firstOrNull { it.SSID?.trim('"') == ssid }?.networkId ?: return false
        return runCatching { wifi?.removeNetwork(id) == true }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    private fun savedConfigs(): List<WifiConfiguration> =
        runCatching { wifi?.configuredNetworks }.getOrNull().orEmpty()

    private fun enable(id: Int): Boolean = runCatching {
        wifi?.disconnect()
        val ok = wifi?.enableNetwork(id, true) == true
        wifi?.reconnect()
        ok
    }.getOrDefault(false)

    /** Tên và mật khẩu điểm phát, chỉ bản System đọc được. */
    fun hotspotInfo(): Pair<String, String>? = runCatching {
        if (Build.VERSION.SDK_INT >= 30) {
            val c = WifiManager::class.java.getMethod("getSoftApConfiguration").invoke(wifi) ?: return@runCatching null
            val ssid = c.javaClass.getMethod("getSsid").invoke(c) as? String
            val pass = c.javaClass.getMethod("getPassphrase").invoke(c) as? String
            ssid.orEmpty() to pass.orEmpty()
        } else {
            val c = WifiManager::class.java.getMethod("getWifiApConfiguration").invoke(wifi) as? WifiConfiguration
                ?: return@runCatching null
            c.SSID.orEmpty().trim('"') to c.preSharedKey.orEmpty().trim('"')
        }
    }.getOrNull()
}

/** Tìm, ghép đôi và kết nối Bluetooth. */
@SuppressLint("MissingPermission")
class BluetoothPicker(private val app: Context, private val adapter: BluetoothAdapter?) {

    private val found = LinkedHashMap<String, BluetoothDevice>()

    fun start() {
        found.clear()
        runCatching {
            if (adapter?.isDiscovering == true) adapter.cancelDiscovery()
            adapter?.startDiscovery()
        }
    }

    fun stop() {
        runCatching { if (adapter?.isDiscovering == true) adapter.cancelDiscovery() }
    }

    fun onFound(intent: Intent) {
        @Suppress("DEPRECATION")
        val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
        found[device.address] = device
    }

    fun paired(): List<BluetoothDevice> = runCatching { adapter?.bondedDevices?.toList() }.getOrNull().orEmpty()

    fun nearby(): List<BluetoothDevice> =
        found.values.filter { !name(it).isNullOrBlank() && !isPaired(it) }

    fun name(device: BluetoothDevice): String? = runCatching { device.name }.getOrNull()

    fun isPaired(device: BluetoothDevice): Boolean =
        runCatching { device.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false)

    fun isConnected(device: BluetoothDevice): Boolean = runCatching {
        BluetoothDevice::class.java.getMethod("isConnected").invoke(device) == true
    }.getOrDefault(false)

    fun pair(device: BluetoothDevice): Boolean {
        stop()
        return runCatching { device.createBond() }.getOrDefault(false)
    }

    /** Màn ô tô thường nhận nhạc và cuộc gọi từ điện thoại nên thử cả hai chiều của mỗi cấu hình. */
    fun connect(device: BluetoothDevice) {
        stop()
        for (profile in intArrayOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET, A2DP_SINK, HEADSET_CLIENT)) {
            runCatching {
                adapter?.getProfileProxy(app, object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(id: Int, proxy: BluetoothProfile) {
                        runCatching {
                            proxy.javaClass.getMethod("connect", BluetoothDevice::class.java).invoke(proxy, device)
                        }
                        runCatching { adapter?.closeProfileProxy(id, proxy) }
                    }

                    override fun onServiceDisconnected(id: Int) = Unit
                }, profile)
            }
        }
    }

    private companion object {
        const val A2DP_SINK = 11
        const val HEADSET_CLIENT = 16
    }
}
