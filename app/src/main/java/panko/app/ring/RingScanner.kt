package panko.app.ring

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Finds rings nearby. Lists rings already connected or paired to the phone first (those don't advertise), then
 * anything advertising the ring's 56ff service or an Anko/RING name, FuckOura (V120) or Panko Ring (V121 on).
 */
@SuppressLint("MissingPermission")
class RingScanner(private val ctx: Context, private val timeoutMs: Long = 30_000) {
    data class Found(val address: String, val name: String, val detail: String, val likelyRing: Boolean)
    data class State(val scanning: Boolean = false, val found: List<Found> = emptyList(), val seenTotal: Int = 0, val error: String? = null)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private val seen = HashSet<String>()
    private var callback: ScanCallback? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    /** Scanning at full power is costly: it stops on its own after [timeoutMs]. */
    private val timeout = Runnable { stop() }

    private fun ringish(name: String?) = name != null &&
        (name.startsWith("Anko", true) || name.startsWith("FuckOura", true) || name.startsWith("Panko", true) || name.contains("RING", true))

    private fun add(f: Found) = _state.update { s ->
        if (s.found.any { it.address == f.address }) s else s.copy(found = (s.found + f).sortedByDescending { it.likelyRing })
    }

    fun start() {
        stop()
        seen.clear()
        _state.value = State(scanning = true)
        val bm = ctx.getSystemService(BluetoothManager::class.java)
        val adapter = bm?.adapter
        if (adapter == null || !adapter.isEnabled) { _state.value = State(error = "Turn Bluetooth on, then try again."); return }
        try {
            for (d in bm.getConnectedDevices(BluetoothProfile.GATT)) add(Found(d.address, d.name ?: "Unnamed device", "connected to this phone", ringish(d.name)))
            for (d in adapter.bondedDevices.orEmpty()) if (ringish(d.name)) add(Found(d.address, d.name ?: "Ring", "paired", true))
        } catch (_: SecurityException) {}
        val scanner = adapter.bluetoothLeScanner ?: run { _state.update { it.copy(scanning = false, error = "This phone can't scan for Bluetooth devices.") }; return }
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, r: ScanResult) {
                val name = r.scanRecord?.deviceName ?: try { r.device.name } catch (_: SecurityException) { null }
                if (seen.add(r.device.address)) _state.update { it.copy(seenTotal = seen.size) }
                val isRing = ringish(name) || r.scanRecord?.serviceUuids?.any { it.uuid == BleTransport.SERVICE } == true
                if (isRing) add(Found(r.device.address, name ?: "Ring", "nearby · ${r.rssi} dBm", true))
                else if (name != null) add(Found(r.device.address, name, "nearby · ${r.rssi} dBm", false))
            }
            override fun onScanFailed(errorCode: Int) {
                _state.update { it.copy(scanning = false, error = "Scanning failed (error $errorCode). Turn Bluetooth off and on, then try again.") }
            }
        }
        callback = cb
        handler.postDelayed(timeout, timeoutMs)
        try { scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb) }
        catch (e: SecurityException) { _state.update { it.copy(scanning = false, error = "Panko needs the Nearby devices permission to scan.") } }
    }

    fun stop() {
        handler.removeCallbacks(timeout)
        val cb = callback ?: return
        callback = null
        try { ctx.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(cb) } catch (_: Exception) {}
        _state.update { it.copy(scanning = false) }
    }
}
