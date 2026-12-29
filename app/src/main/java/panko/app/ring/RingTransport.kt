package panko.app.ring

import android.os.Handler
import panko.core.RingSimulator
import panko.core.SyntheticLife
import java.time.ZoneId

/**
 * How [RingService] talks to a ring: 20-byte packets out, notifications in. The real ring is reached over Bluetooth
 * ([BleTransport]); [SimTransport] talks to [RingSimulator] so the whole app can run without a ring.
 * All calls and callbacks happen on the service's ring thread.
 */
interface RingTransport {
    enum class State { IDLE, CONNECTING, DISCOVERING, READY, DISCONNECTED }

    interface Listener {
        fun onState(state: State, detail: String)
        fun onReady()
        fun onPacket(p: ByteArray)
        fun onSent(p: ByteArray)
        /** Something worth a line in the event log that doesn't change the link's state. */
        fun onWarning(message: String) {}
        /** Signal strength of the open link, dBm (answer to [readRssi]). */
        fun onRssi(dbm: Int) {}
    }

    val state: State
    val address: String?
    val bluetoothOn: Boolean
    /** The last failure won't go away by retrying (not a ring, bad address, no permission): stop and say so. */
    val failedPermanently: Boolean get() = false
    /** The permanent failure was a device without the ring service. On a ring that has worked before this is a
     *  bad discovery over a poor link, not a wrong device, so the session keeps trying. */
    val serviceMissing: Boolean get() = false
    fun connect(address: String, autoConnect: Boolean)
    fun close()
    fun send(p: ByteArray)
    /** Asks for the link's signal strength; the answer comes to [Listener.onRssi]. False if there's no link. */
    fun readRssi(): Boolean = false
    /**
     * Asks the phone for a fast link ([on]) or back to the normal one. The fast one moves a day of history several
     * times quicker and costs the ring more power, so it is only held while a long sync runs.
     */
    fun fastLink(on: Boolean) {}
}

/**
 * The simulated ring: same packets, same quirks, answered by [RingSimulator] with realistic delays. Used by demo mode
 * and on the emulator, where there is no Bluetooth.
 */
class SimTransport(private val handler: Handler, private val listener: RingTransport.Listener, zone: ZoneId) : RingTransport {
    companion object { const val ADDRESS = "00:00:00:00:00:5E" }

    private val sim = RingSimulator(SyntheticLife(zone), { System.currentTimeMillis() })
    override var state = RingTransport.State.IDLE; private set
    override var address: String? = null; private set
    override val bluetoothOn: Boolean get() = true

    private val ticker = object : Runnable {
        override fun run() {
            if (state != RingTransport.State.READY) return
            sim.tick().forEach(listener::onPacket)
            handler.postDelayed(this, 1000)
        }
    }

    override fun connect(address: String, autoConnect: Boolean) {
        this.address = address
        state = RingTransport.State.CONNECTING; listener.onState(state, "Connecting to the simulated ring")
        handler.postDelayed({
            state = RingTransport.State.READY; listener.onState(state, "Ready")
            listener.onReady()
            handler.post(ticker)
        }, 600)
    }

    override fun close() {
        handler.removeCallbacks(ticker)
        if (state != RingTransport.State.IDLE) { state = RingTransport.State.IDLE; listener.onState(state, "Closed") }
    }

    private var simRssi = -70.0
    override fun readRssi(): Boolean {
        if (state != RingTransport.State.READY) return false
        // a slow random walk, as if someone were moving around the room with the phone
        simRssi = (simRssi + (Math.random() - 0.5) * 6).coerceIn(-92.0, -48.0)
        handler.postDelayed({ listener.onRssi(simRssi.toInt()) }, 30)
        return true
    }

    override fun send(p: ByteArray) {
        if (state != RingTransport.State.READY) return
        listener.onSent(p)
        for (e in sim.onWrite(p)) handler.postDelayed({ if (state == RingTransport.State.READY) listener.onPacket(e.packet) }, e.delayMs)
    }
}
