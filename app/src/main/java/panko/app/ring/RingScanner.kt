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
import panko.core.RingCatalog

/**
 * Finds rings nearby. Lists rings already connected or paired to the phone first (those don't advertise), then
 * anything advertising the ring's 56ff service or an Anko/RING name, FuckOura (V120) or Panko Ring (V121 on).
 * A ring on factory firmware says which model it is in its name ([RingCatalog]), and the signal strength of each
 * ring nearby keeps updating while the list is open, so two rings of the same model can be told apart by holding one
 * against the phone.
 */
@SuppressLint("MissingPermission")
class RingScanner(private val ctx: Context, private val timeoutMs: Long = 30_000) {
    data class Found(val address: String, val name: String, val detail: String, val likelyRing: Boolean) {
        /** Size and colour, when the name says them (a ring on factory firmware). */
        val model: RingCatalog.Model? get() = RingCatalog.fromName(name)
    }
    data class State(val scanning: Boolean = false, val found: List<Found> = emptyList(), val seenTotal: Int = 0, val error: String? = null)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private val seen = HashSet<String>()
    /** The signal strength each row shows; a row is redrawn only when it has moved [RSSI_STEP] from this. */
    private val shownRssi = HashMap<String, Int>()
    private var callback: ScanCallback? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    /** Scanning at full power is costly: it stops on its own after [timeoutMs]. */
    private val timeout = Runnable { stop() }

    private fun ringish(name: String?) = name != null &&
        (name.startsWith("Anko", true) || name.startsWith("FuckOura", true) || name.startsWith("Panko", true) || name.contains("RING", true))

    private fun add(f: Found) = _state.update { s ->
        if (s.found.any { it.address == f.address }) s else s.copy(found = (s.found + f).sortedByDescending { it.likelyRing })
    }

    /** A ring heard over the air: added once, then kept in its place (rows that jump get mis-tapped) with a fresh signal. */
    private fun heard(address: String, name: String?, rssi: Int, isRing: Boolean) {
        val shown = shownRssi[address]
        if (shown != null && kotlin.math.abs(rssi - shown) < RSSI_STEP) return
        shownRssi[address] = rssi
        val detail = "${RingCatalog.nearness(rssi)} · $rssi dBm"
        if (shown == null) { add(Found(address, name ?: "Ring", detail, isRing)); return }
        _state.update { s -> s.copy(found = s.found.map { f ->
            // a row from the paired/connected list keeps its wording; a nameless ring takes its name once it's heard
            if (f.address != address || !f.detail.endsWith("dBm")) f
            else f.copy(detail = detail, name = if (f.name == "Ring" && name != null) name else f.name)
        }) }
    }

    fun start() {
        stop()
        seen.clear(); shownRssi.clear()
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
                if (isRing || name != null) heard(r.device.address, name, r.rssi, isRing)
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

    private companion object { const val RSSI_STEP = 4 }

    fun stop() {
        handler.removeCallbacks(timeout)
        val cb = callback ?: return
        callback = null
        try { ctx.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(cb) } catch (_: Exception) {}
        _state.update { it.copy(scanning = false) }
    }
}
