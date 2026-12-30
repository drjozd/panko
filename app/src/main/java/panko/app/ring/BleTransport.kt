package panko.app.ring

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.os.Handler
import java.util.ArrayDeque
import java.util.UUID

/**
 * One GATT connection to the ring, with a strict one-operation-at-a-time queue (Android drops overlapping GATT
 * operations silently). Everything runs on [handler]'s thread; callbacks from the Bluetooth stack are re-posted there.
 */
@SuppressLint("MissingPermission")
class BleTransport(
    private val ctx: Context,
    private val handler: Handler,
    private val listener: RingTransport.Listener,
) : RingTransport {
    companion object {
        val SERVICE: UUID = UUID.fromString("000056ff-0000-1000-8000-00805f9b34fb")
        val WRITE: UUID = UUID.fromString("000033f3-0000-1000-8000-00805f9b34fb")
        val NOTIFY: UUID = UUID.fromString("000033f4-0000-1000-8000-00805f9b34fb")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val OP_TIMEOUT_MS = 2500L
        private const val DISCOVERY_TIMEOUT_MS = 12_000L
    }

    override var state = RingTransport.State.IDLE; private set
    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private val queue = ArrayDeque<ByteArray>()
    private var busy = false
    private var opToken = 0
    override var address: String? = null; private set

    override val bluetoothOn: Boolean get() = adapter?.isEnabled == true

    private val adapter: BluetoothAdapter? get() = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    override var failedPermanently = false; private set
    override var serviceMissing = false; private set
    /** In the background (autoConnect) phase a dropped link is re-armed inside the Bluetooth stack, so getting the
     *  ring back needs no timer on our side: the phone can sleep (Doze) and still reconnect when the ring returns. */
    private var autoMode = false

    override fun connect(address: String, autoConnect: Boolean) {
        close()
        failedPermanently = false; serviceMissing = false
        autoMode = autoConnect
        val a = adapter ?: run { setState(RingTransport.State.DISCONNECTED, "Bluetooth unavailable"); return }
        if (!a.isEnabled) { setState(RingTransport.State.DISCONNECTED, "Bluetooth is off"); return }
        this.address = address
        val dev: BluetoothDevice = try { a.getRemoteDevice(address) } catch (e: IllegalArgumentException) {
            failedPermanently = true; setState(RingTransport.State.DISCONNECTED, "Bad address"); return
        }
        setState(RingTransport.State.CONNECTING, if (autoConnect) "Waiting for the ring" else "Connecting")
        gatt = try { dev.connectGatt(ctx, autoConnect, callback, BluetoothDevice.TRANSPORT_LE) }
        catch (e: SecurityException) { null }
        if (gatt == null) { failedPermanently = true; setState(RingTransport.State.DISCONNECTED, "Bluetooth permission missing") }
    }

    override fun close() {
        queue.clear(); busy = false; opToken++; retries = 0
        writeChar = null
        gatt?.let { try { it.disconnect(); it.close() } catch (_: Exception) {} }
        gatt = null
        if (state != RingTransport.State.IDLE) setState(RingTransport.State.IDLE, "Closed")
    }

    override fun send(p: ByteArray) {
        if (state != RingTransport.State.READY) return
        queue.add(p)
        pump()
    }

    private var retries = 0

    override fun readRssi(): Boolean {
        if (state != RingTransport.State.READY) return false
        return try { gatt?.readRemoteRssi() == true } catch (_: SecurityException) { false }
    }

    override fun fastLink(on: Boolean) {
        if (state != RingTransport.State.READY || on == fast) return
        val priority = if (on) BluetoothGatt.CONNECTION_PRIORITY_HIGH else BluetoothGatt.CONNECTION_PRIORITY_BALANCED
        try { if (gatt?.requestConnectionPriority(priority) == true) fast = on } catch (_: SecurityException) {}
    }
    /** The link was last asked to be fast; a new connection starts on the normal one. */
    private var fast = false

    private fun pump() {
        if (busy || queue.isEmpty()) return
        val g = gatt ?: return
        val c = writeChar ?: return
        val p = queue.poll() ?: return
        busy = true
        val token = ++opToken
        val type = if (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0)
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        val ok = try {
            if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, p, type) == android.bluetooth.BluetoothStatusCodes.SUCCESS
            else @Suppress("DEPRECATION") run { c.writeType = type; c.value = p; g.writeCharacteristic(c) }
        } catch (e: Exception) { false }   // permission taken away, or the Bluetooth stack went down mid-call
        if (!ok) {
            // the stack is still busy with the previous write (or refused): put it back and retry shortly
            busy = false
            if (retries++ < 6) queue.addFirst(p) else { retries = 0; listener.onWarning("A packet couldn't be sent and was dropped (0x%02x)".format(p[0])) }
            handler.postDelayed({ if (opToken == token) pump() }, 80)
            return
        }
        retries = 0
        listener.onSent(p)
        // onCharacteristicWrite releases the queue (Android reports no-response writes too);
        // the timer only covers a callback that never comes
        val fallback = if (type == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) 150L else OP_TIMEOUT_MS
        handler.postDelayed({ if (opToken == token && busy) { busy = false; pump() } }, fallback)
    }

    private fun setState(s: RingTransport.State, detail: String) {
        state = s
        listener.onState(s, detail)
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            handler.post {
                if (g != gatt) return@post
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    setState(RingTransport.State.DISCOVERING, "Connected, discovering")
                    g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED)
                    fast = false
                    handler.postDelayed({ if (g == gatt) g.discoverServices() }, 300)
                    // Android sometimes never answers discovery; don't sit in DISCOVERING forever
                    handler.postDelayed({
                        if (g == gatt && state == RingTransport.State.DISCOVERING) drop(g, "Service discovery timed out")
                    }, DISCOVERY_TIMEOUT_MS)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    if (autoMode && rearm(g)) setState(RingTransport.State.CONNECTING, "Waiting for the ring to come back in range")
                    else drop(g, "Disconnected (status $status)")
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            handler.post {
                if (g != gatt) return@post
                // a failed discovery says nothing about the device; retry the whole connection instead of blaming it
                if (status != BluetoothGatt.GATT_SUCCESS) { drop(g, "Service discovery failed (status $status)"); return@post }
                val svc = g.getService(SERVICE)
                val w = svc?.getCharacteristic(WRITE)
                val n = svc?.getCharacteristic(NOTIFY)
                if (w == null || n == null) {
                    autoMode = false; failedPermanently = true; serviceMissing = true
                    drop(g, "This device has no 56ff ring service"); return@post
                }
                writeChar = w
                g.setCharacteristicNotification(n, true)
                val d = n.getDescriptor(CCCD)
                if (d == null) { ready() ; return@post }
                val value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                val ok = if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, value) == android.bluetooth.BluetoothStatusCodes.SUCCESS
                else @Suppress("DEPRECATION") run { d.value = value; g.writeDescriptor(d) }
                if (!ok) handler.postDelayed({ if (g == gatt && state == RingTransport.State.DISCOVERING) ready() }, 500)
                else handler.postDelayed({ if (g == gatt && state == RingTransport.State.DISCOVERING) ready() }, OP_TIMEOUT_MS)
            }
        }

        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) handler.post { if (g == gatt) listener.onRssi(rssi) }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            handler.post { if (g == gatt && state == RingTransport.State.DISCOVERING) ready() }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            handler.post {
                if (g != gatt) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) listener.onWarning("The ring refused a write (status $status)")
                busy = false; opToken++; pump()
            }
        }

        // API 33+
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            val copy = value.copyOf()
            handler.post { if (g == gatt) listener.onPacket(copy) }
        }

        // API < 33
        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION") val copy = c.value?.copyOf() ?: return
            handler.post { if (g == gatt) listener.onPacket(copy) }
        }
    }

    /** Keeps the same GATT object and asks the stack to connect again whenever the ring is back. */
    private fun rearm(g: BluetoothGatt): Boolean {
        queue.clear(); busy = false; opToken++; retries = 0; writeChar = null
        return try { g.connect() } catch (_: Exception) { false }
    }

    /** Ends this connection in one step (one DISCONNECTED, no IDLE first), so the service reconnects cleanly. */
    private fun drop(g: BluetoothGatt, why: String) {
        queue.clear(); busy = false; opToken++; retries = 0; writeChar = null
        try { g.disconnect(); g.close() } catch (_: Exception) {}
        gatt = null
        setState(RingTransport.State.DISCONNECTED, why)
    }

    private fun ready() {
        setState(RingTransport.State.READY, "Ready")
        listener.onReady()
        pump()
    }
}
