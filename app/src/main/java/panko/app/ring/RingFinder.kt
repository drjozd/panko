package panko.app.ring

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import panko.core.Proximity

/**
 * Find-my-ring: warmer or colder from the ring's signal strength. Two sources feed one [Proximity]:
 * - the ring's advertisements, while nothing is connected to it (a continuous scan for its address);
 * - the open link, while Panko is connected (the ring stops advertising then): [onLink] with the service's readings.
 * Everything runs on the main thread.
 */
@SuppressLint("MissingPermission")
class RingFinder(private val ctx: Context, private val address: String?) {
    data class State(val reading: Proximity.Reading, val viaLink: Boolean, val error: String?)

    private val proximity = Proximity()
    private val handler = Handler(Looper.getMainLooper())
    private var callback: ScanCallback? = null
    private var lastLinkAt = 0L
    private var lastHeardViaLink = false
    private var error: String? = null

    private val _state = MutableStateFlow(snapshot())
    val state: StateFlow<State> = _state.asStateFlow()

    private val tick = object : Runnable {
        override fun run() { _state.value = snapshot(); handler.postDelayed(this, 250) }
    }

    private fun now() = SystemClock.elapsedRealtime()
    private fun snapshot() = State(proximity.read(now()), lastHeardViaLink, error)

    fun start() {
        stop()
        proximity.reset()
        error = null
        handler.post(tick)
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) { error = "Turn Bluetooth on, then try again."; return }
        val scanner = adapter.bluetoothLeScanner ?: run { error = "This phone can't scan for Bluetooth devices."; return }
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, r: ScanResult) {
                if (address != null && !r.device.address.equals(address, true)) return
                if (address == null) {
                    val name = r.scanRecord?.deviceName
                    val ring = name?.startsWith("Anko", true) == true || name?.startsWith("FuckOura", true) == true || name?.startsWith("Panko", true) == true ||
                        r.scanRecord?.serviceUuids?.any { it.uuid == BleTransport.SERVICE } == true
                    if (!ring) return
                }
                proximity.add(r.rssi, now()); lastHeardViaLink = false
            }
            override fun onScanFailed(errorCode: Int) {
                error = if (errorCode == SCAN_FAILED_APPLICATION_REGISTRATION_FAILED)
                    "Bluetooth is stuck. Turn it off and on, then try again." else "Scanning failed (error $errorCode)."
            }
        }
        callback = cb
        val filters = address?.let { listOf(ScanFilter.Builder().setDeviceAddress(it.uppercase()).build()) }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES).setReportDelay(0).build()
        try { scanner.startScan(filters, settings, cb) }
        catch (_: SecurityException) { error = "Panko needs the Nearby devices permission to scan." }
        catch (_: IllegalArgumentException) { scanner.startScan(null, settings, cb) }
    }

    /** A reading over the open link (from [LiveRing.rssi]); only new ones count. */
    fun onLink(dbm: Int?, atMs: Long) {
        if (dbm == null || atMs <= lastLinkAt) return
        lastLinkAt = atMs
        proximity.add(dbm, atMs); lastHeardViaLink = true
    }

    fun stop() {
        handler.removeCallbacks(tick)
        val cb = callback ?: return
        callback = null
        try { ctx.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(cb) } catch (_: Exception) {}
    }
}
