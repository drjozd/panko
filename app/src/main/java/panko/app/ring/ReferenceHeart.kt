package panko.app.ring

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import panko.app.data.Db
import panko.core.HeartRateMeasurement
import java.util.UUID

/**
 * A second heart-rate source to check the ring against: a sports watch or chest strap that broadcasts the Bluetooth
 * standard's heart rate (service 180D). Every value it sends goes to the `ref_hr` table with the phone's time, so the
 * ring's readings and workouts can be compared with it afterwards. For testing (Developer page), not a feature.
 *
 * It finds the first device advertising the service, remembers it, and keeps the connection: after a drop Android
 * reconnects when the device is back in reach. Only reads; nothing is written to the watch but the request to notify.
 * Everything runs on the main thread except the values, which arrive on Bluetooth's own thread.
 */
@SuppressLint("MissingPermission") // only started from the service, which runs once Nearby devices is granted
class ReferenceHeart(private val ctx: Context, private val db: Db) {
    data class State(val on: Boolean = false, val status: String = "Off", val name: String? = null, val bpm: Int? = null, val atMs: Long = 0, val values: Long = 0)

    companion object {
        val SERVICE: UUID = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb")
        val MEASUREMENT: UUID = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb")
        private const val SCAN_MS = 30_000L
        private const val PREFS = "reference_heart"
        private val _state = MutableStateFlow(State())
        val state: StateFlow<State> = _state
    }

    private val main = Handler(Looper.getMainLooper())
    private val store = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private var gatt: BluetoothGatt? = null
    private var scan: ScanCallback? = null
    private val scanTimeout = Runnable {
        stopScan()
        if (gatt == null) { store.edit().putBoolean("on", false).apply(); set { State(status = "No heart rate broadcast found. Start it on the watch, then try again.") } }
    }

    private fun set(f: (State) -> State) = _state.update(f)
    private fun adapter() = ctx.getSystemService(BluetoothManager::class.java)?.adapter

    /** After the service restarts: carry on with the device used last, if this was left on. */
    fun resume() { if (store.getBoolean("on", false)) store.getString("address", null)?.let { connect(it, store.getString("name", null), auto = true) } }

    fun start() = main.post {
        if (_state.value.on) return@post
        val a = adapter()
        if (a == null || !a.isEnabled) { set { State(status = "Bluetooth is off.") }; return@post }
        store.edit().putBoolean("on", true).apply()
        set { State(on = true, status = "Looking for a heart rate broadcast…") }
        val scanner = a.bluetoothLeScanner ?: run { set { State(status = "This phone can't scan for Bluetooth devices.") }; return@post }
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, r: ScanResult) {
                if (scan == null) return
                stopScan()
                val name = r.scanRecord?.deviceName ?: try { r.device.name } catch (_: SecurityException) { null }
                connect(r.device.address, name, auto = false)
            }
            override fun onScanFailed(errorCode: Int) { scan = null; set { State(status = "Couldn't scan (error $errorCode).") } }
        }
        scan = cb
        try {
            scanner.startScan(listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build()),
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
            main.postDelayed(scanTimeout, SCAN_MS)
        } catch (e: Exception) { scan = null; set { State(status = "Couldn't scan: ${e.message}") } }
    }

    private fun stopScan() {
        main.removeCallbacks(scanTimeout)
        val cb = scan ?: return
        scan = null
        try { adapter()?.bluetoothLeScanner?.stopScan(cb) } catch (_: Exception) {}
    }

    fun stop() = main.post {
        stopScan()
        store.edit().putBoolean("on", false).apply()
        closeGatt()
        set { State() }
    }

    /** The service is going away: let go without forgetting that this was on. */
    fun close() = main.post { stopScan(); closeGatt() }

    private fun closeGatt() { gatt?.let { try { it.disconnect(); it.close() } catch (_: Exception) {} }; gatt = null }

    private fun connect(address: String, name: String?, auto: Boolean) {
        val dev = try { adapter()?.getRemoteDevice(address) } catch (_: Exception) { null }
        if (dev == null) { set { State(status = "Bluetooth is off.") }; return }
        store.edit().putString("address", address).putString("name", name).apply()
        closeGatt()
        set { State(on = true, status = if (auto) "Waiting for ${name ?: "the watch"}…" else "Connecting to ${name ?: "the watch"}…", name = name) }
        gatt = try { dev.connectGatt(ctx, auto, callback, BluetoothDevice.TRANSPORT_LE) } catch (e: Exception) { null }
        if (gatt == null) set { it.copy(status = "Couldn't connect.") }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) { try { g.discoverServices() } catch (_: Exception) {} }
            else if (newState == BluetoothProfile.STATE_DISCONNECTED) main.post {
                if (g !== gatt || !_state.value.on) return@post
                db.log("Reference heart rate: ${_state.value.name ?: "device"} disconnected (status $status); waiting for it")
                // a fresh connection that waits for the device, however long it is away
                val address = g.device.address
                connect(address, _state.value.name, auto = true)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val c = g.getService(SERVICE)?.getCharacteristic(MEASUREMENT)
            val d = c?.getDescriptor(BleTransport.CCCD)
            if (c == null || d == null) { main.post { set { it.copy(status = "That device doesn't broadcast a heart rate.") } }; return }
            try {
                g.setCharacteristicNotification(c, true)
                val value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, value) else @Suppress("DEPRECATION") run { d.value = value; g.writeDescriptor(d) }
            } catch (_: Exception) {}
            db.log("Reference heart rate: connected to ${_state.value.name ?: g.device.address}")
            main.post { set { it.copy(status = "Connected. Waiting for a value…") } }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) = onValue(c, value)

        @Deprecated("Android 12 and older deliver values here")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= 33) return   // the other overload has it already
            @Suppress("DEPRECATION") val copy = c.value?.copyOf() ?: return
            onValue(c, copy)
        }
    }

    private fun onValue(c: BluetoothGattCharacteristic, value: ByteArray) {
        if (c.uuid != MEASUREMENT) return
        val bpm = HeartRateMeasurement.parse(value) ?: return
        val now = System.currentTimeMillis()
        try { db.putReferenceHeart(now, bpm, _state.value.name) } catch (_: Exception) {}
        set { it.copy(status = "Connected", bpm = bpm, atMs = now, values = it.values + 1) }
    }
}
