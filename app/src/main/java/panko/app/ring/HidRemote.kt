package panko.app.ring

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors

/** What the Gestures screen shows about the remote. Plain data, so screens and tests don't need Bluetooth. */
data class RemoteStatus(
    val state: State = State.OFF,
    /** The TV or computer it's connected to (or last was). */
    val host: String? = null,
) {
    enum class State { OFF, UNSUPPORTED, STARTING, READY, CONNECTED }
}

/**
 * The phone as a Bluetooth remote (Android's HID device profile, Android 9+): a keyboard for the arrow pad and OK,
 * plus a consumer-control page for volume, media keys, Home and Back. Any TV, Chromecast or computer that takes a
 * Bluetooth keyboard or remote can pair with it, and ring gestures then press its keys.
 *
 * Some phone makers leave the profile out; then [status] says UNSUPPORTED.
 */
@SuppressLint("MissingPermission") // only started after Nearby devices (BLUETOOTH_CONNECT) is granted
class HidRemote(private val ctx: Context, private val log: (String) -> Unit, private val lastHost: () -> String?, private val saveHost: (String) -> Unit,
                /** A TV or computer connected (true) or went away (false). */
                private val onHost: (Boolean) -> Unit = {}) {
    private val _status = MutableStateFlow(RemoteStatus())
    val status: StateFlow<RemoteStatus> = _status.asStateFlow()

    private val adapter: BluetoothAdapter? = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager?)?.adapter
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var hid: BluetoothHidDevice? = null
    @Volatile private var host: BluetoothDevice? = null
    @Volatile private var wanted = false
    @Volatile private var proxyPending = false

    fun start() {
        if (wanted) return
        wanted = true
        val a = adapter ?: run { set(RemoteStatus.State.UNSUPPORTED); return }
        set(RemoteStatus.State.STARTING)
        if (hid != null) { register(hid!!); return }   // a proxy from an earlier start is still here
        if (proxyPending) return
        proxyPending = true
        val ok = try { a.getProfileProxy(ctx, listener, BluetoothProfile.HID_DEVICE) } catch (e: Exception) { false }
        if (!ok) { proxyPending = false; set(RemoteStatus.State.UNSUPPORTED); log("Bluetooth remote: this phone doesn't offer the HID device profile") }
        // some phones accept the request but never deliver the profile
        main.postDelayed({ if (wanted && _status.value.state == RemoteStatus.State.STARTING && hid == null) {
            set(RemoteStatus.State.UNSUPPORTED); log("Bluetooth remote: the HID device profile never came up on this phone") } }, 6_000)
    }

    /** Unregisters but keeps the profile proxy, so a quick off-and-on doesn't race a second proxy. */
    fun stop() {
        wanted = false
        try { hid?.let { h -> host?.let { h.disconnect(it) }; h.unregisterApp() } } catch (_: Exception) {}
        host = null
        set(RemoteStatus.State.OFF)
    }

    /** Paired devices you could connect to: address to name. */
    fun pairedDevices(): List<Pair<String, String>> =
        try { adapter?.bondedDevices.orEmpty().map { it.address to (it.name ?: it.address) }.sortedBy { it.second } } catch (e: Exception) { emptyList() }

    fun connect(address: String): Boolean {
        val h = hid ?: return false
        val d = try { adapter?.getRemoteDevice(address) } catch (e: Exception) { null } ?: return false
        return try { h.connect(d) } catch (e: Exception) { log("Bluetooth remote: connect failed: ${e.message}"); false }
    }

    /** Presses and releases one key on the connected host. False if nothing is connected. */
    fun send(id: String): Boolean {
        val h = hid ?: return false
        // the TV went to sleep since: ask it back for next time
        val d = host ?: run { lastHost()?.let(::connect); return false }
        val key = KEYS[id] ?: return false
        return try {
            when (key) {
                is Key.Keyboard -> {
                    h.sendReport(d, KEYBOARD_ID, byteArrayOf(0, 0, key.usage.toByte(), 0, 0, 0, 0, 0))
                    h.sendReport(d, KEYBOARD_ID, ByteArray(8))
                }
                is Key.Consumer -> {
                    h.sendReport(d, CONSUMER_ID, byteArrayOf((key.usage and 0xff).toByte(), (key.usage shr 8).toByte()))
                    h.sendReport(d, CONSUMER_ID, ByteArray(2))
                }
            }
            true
        } catch (e: Exception) { log("Bluetooth remote: send failed: ${e.message}"); false }
    }

    private fun register(h: BluetoothHidDevice) {
        val sdp = BluetoothHidDeviceAppSdpSettings("Panko remote", "Ring gestures as a remote", "Panko",
            BluetoothHidDevice.SUBCLASS1_COMBO, DESCRIPTOR)
        val ok = try { h.registerApp(sdp, null, null, executor, callback) } catch (e: SecurityException) {
            set(RemoteStatus.State.OFF); log("Bluetooth remote: needs the Nearby devices permission"); return
        } catch (e: Exception) { false }
        if (!ok) { set(RemoteStatus.State.UNSUPPORTED); log("Bluetooth remote: registering failed (another app may be acting as a remote)") }
    }

    private fun set(state: RemoteStatus.State, hostName: String? = _status.value.host) { main.post { _status.value = RemoteStatus(state, hostName) } }

    private val listener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            proxyPending = false
            val h = proxy as BluetoothHidDevice
            hid = h
            if (wanted) register(h)
        }

        override fun onServiceDisconnected(profile: Int) { hid = null; host = null; proxyPending = false; if (wanted) set(RemoteStatus.State.STARTING) }
    }

    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            if (!registered) { if (wanted) set(RemoteStatus.State.STARTING); return }
            set(RemoteStatus.State.READY)
            // reconnect to the TV or computer it was last paired with
            val again = pluggedDevice?.address ?: lastHost()
            if (again != null) connect(again)
        }

        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            val name = try { device.name } catch (e: Exception) { null } ?: device.address
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> {
                    host = device; saveHost(device.address)
                    set(RemoteStatus.State.CONNECTED, name); log("Bluetooth remote: connected to $name"); onHost(true)
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    // only the connected TV going away counts: a failed attempt to reach another one doesn't
                    val wasHost = host?.address == device.address
                    if (wasHost) host = null
                    if (wanted) set(RemoteStatus.State.READY, name)
                    log("Bluetooth remote: $name disconnected"); if (wasHost) onHost(false)
                }
            }
        }

        override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) {
            // some hosts ask for the current state once: nothing is pressed
            val size = if (id == KEYBOARD_ID.toByte()) 8 else 2
            try { hid?.replyReport(device, type, id, ByteArray(size)) } catch (_: Exception) {}
        }
    }

    private sealed class Key {
        class Keyboard(val usage: Int) : Key()
        class Consumer(val usage: Int) : Key()
    }

    companion object {
        private const val KEYBOARD_ID = 1
        private const val CONSUMER_ID = 2

        /** Remote actions, as they appear in the gesture action list. */
        val ACTIONS = listOf(
            "hid_vol_up" to "Remote: volume up", "hid_vol_down" to "Remote: volume down", "hid_mute" to "Remote: mute",
            "hid_play_pause" to "Remote: play / pause", "hid_next" to "Remote: next", "hid_prev" to "Remote: previous",
            "hid_up" to "Remote: up", "hid_down" to "Remote: down", "hid_left" to "Remote: left", "hid_right" to "Remote: right",
            "hid_ok" to "Remote: OK", "hid_back" to "Remote: back", "hid_home" to "Remote: home",
        )

        private val KEYS: Map<String, Key> = mapOf(
            // HID keyboard usages (page 0x07): arrows and Enter, which TVs treat as the arrow pad and OK
            "hid_right" to Key.Keyboard(0x4F), "hid_left" to Key.Keyboard(0x50), "hid_down" to Key.Keyboard(0x51),
            "hid_up" to Key.Keyboard(0x52), "hid_ok" to Key.Keyboard(0x28),
            // consumer control (page 0x0C)
            "hid_vol_up" to Key.Consumer(0xE9), "hid_vol_down" to Key.Consumer(0xEA), "hid_mute" to Key.Consumer(0xE2),
            "hid_play_pause" to Key.Consumer(0xCD), "hid_next" to Key.Consumer(0xB5), "hid_prev" to Key.Consumer(0xB6),
            "hid_home" to Key.Consumer(0x223), "hid_back" to Key.Consumer(0x224),
            // pause only (not a toggle), for the sleep automations: a paused TV stays paused
            "hid_pause" to Key.Consumer(0xB1),
        )

        /** Report 1: a standard 8-byte boot keyboard. Report 2: one 16-bit consumer-control usage. */
        private val DESCRIPTOR = byteArrayOf(
            0x05, 0x01, 0x09, 0x06, 0xA1.toByte(), 0x01, 0x85.toByte(), 0x01,
            0x05, 0x07, 0x19, 0xE0.toByte(), 0x29, 0xE7.toByte(), 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95.toByte(), 0x08, 0x81.toByte(), 0x02,
            0x95.toByte(), 0x01, 0x75, 0x08, 0x81.toByte(), 0x01,
            0x95.toByte(), 0x06, 0x75, 0x08, 0x15, 0x00, 0x25, 0x65, 0x05, 0x07, 0x19, 0x00, 0x29, 0x65, 0x81.toByte(), 0x00,
            0xC0.toByte(),
            0x05, 0x0C, 0x09, 0x01, 0xA1.toByte(), 0x01, 0x85.toByte(), 0x02,
            0x15, 0x00, 0x26, 0xFF.toByte(), 0x03, 0x19, 0x00, 0x2A, 0xFF.toByte(), 0x03, 0x75, 0x10, 0x95.toByte(), 0x01, 0x81.toByte(), 0x00,
            0xC0.toByte(),
        )
    }
}
