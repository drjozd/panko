package panko.app.ring

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import panko.core.FirmwareImage
import panko.core.Suota
import panko.core.SuotaRun
import java.util.UUID

/** A firmware update as the screens see it. Immutable; a new copy is published as it goes. */
data class FirmwareUpdate(
    val phase: Phase = Phase.IDLE,
    /** What the ring ran before ("1.209", "V125"), and what is going on. */
    val from: String? = null,
    val to: String = "",
    val sentBytes: Int = 0,
    val totalBytes: Int = 0,
    val sentPackets: Int = 0,
    val totalPackets: Int = 0,
    /** Bytes a second, smoothed over about a second; and its history, one point every [SAMPLE_MS]. */
    val speed: Float = 0f,
    val speedHistory: List<Float> = emptyList(),
    /** The last few data packets sent, newest last. */
    val recent: List<Packet> = emptyList(),
    val startedAtMs: Long = 0,
    val elapsedMs: Long = 0,
    /** What is happening, or why it stopped, in plain words. */
    val message: String = "",
) {
    enum class Phase { IDLE, CONNECTING, SENDING, CHECKING, RESTARTING, REJOINING, DONE, FAILED, CANCELLED }
    data class Packet(val number: Int, val offset: Int, val hex: String)

    val running: Boolean get() = phase in RUNNING
    val progress: Float get() = if (totalBytes == 0) 0f else sentBytes.toFloat() / totalBytes
    /** Cancelling is safe until the ring has been told to install. */
    val cancellable: Boolean get() = phase == Phase.CONNECTING || phase == Phase.SENDING || phase == Phase.CHECKING

    companion object {
        const val SAMPLE_MS = 200L
        val RUNNING = setOf(Phase.CONNECTING, Phase.SENDING, Phase.CHECKING, Phase.RESTARTING, Phase.REJOINING)
    }
}

/**
 * Sends a firmware file to the ring over SUOTA (Renesas/Dialog service FEF5) on a Bluetooth connection of its own,
 * while [RingSession] has let go of the ring. The steps and their checks are [Suota.plan] and [SuotaRun], tested in
 * core; this class only does the Bluetooth work. Everything runs on [handler]'s thread.
 *
 * Safety: the ring writes the incoming image to a staging area, never over the firmware it runs, until it has the
 * whole image, has checked it (XOR, and on Panko firmware the CRC32 too) and gets the reboot command. Any failure
 * before that, including a dropped link or a cancel, leaves the ring as it was.
 */
@SuppressLint("MissingPermission")
class FirmwareUpdater(
    private val ctx: Context,
    private val handler: Handler,
    private val publish: ((FirmwareUpdate) -> FirmwareUpdate) -> Unit,
    private val log: (String) -> Unit,
    /** Called once: true when the ring took the reboot command (it is installing now), false otherwise. */
    private val onEnd: (installing: Boolean) -> Unit,
) {
    companion object {
        val SERVICE: UUID = UUID.fromString("0000fef5-0000-1000-8000-00805f9b34fb")
        val MEM_DEV: UUID = UUID.fromString("8082caa8-41a6-4021-91c6-56f9b954cc34")
        val GPIO_MAP: UUID = UUID.fromString("724249f0-5ec3-4b5f-8804-42345af08651")
        val PATCH_LEN: UUID = UUID.fromString("9d84b9a3-000c-49d8-9183-855b673fda31")
        val PATCH_DATA: UUID = UUID.fromString("457871e8-d516-4ca1-9116-57d0b17b9cb2")
        val STATUS: UUID = UUID.fromString("5f78df94-798c-46f5-990a-b3eb6a065c88")
        private const val CONNECT_TIMEOUT_MS = 15_000L
        private const val CONNECT_TRIES = 3
        private const val WRITE_TIMEOUT_MS = 4_000L
        /**
         * The end command: the ring reads the whole staged image back from flash and checks it before it acknowledges
         * the write. An idle ring takes 1.2 to 1.6 s over that (measured on 1.221, 25 Dec 2026), but rings on 1.219
         * were seen to take longer than [WRITE_TIMEOUT_MS], which ended updates that had sent every byte. Waiting costs
         * nothing: the ring installs nothing until the reboot command.
         */
        private const val END_TIMEOUT_MS = 45_000L
        /** A link interval, in units of 1.25 ms, at or above which the ring's check is safe (40 ms). */
        private const val SLOW_INTERVAL = 32
        /** After the link has slowed: how long before the end command, so the ring has caught up with anything queued. */
        private const val SLOW_SETTLE_MS = 2_000L
        /** A request to slow the link can be ignored: ask again this often until it has. */
        private const val SLOW_ASK_EVERY_MS = 3_000L
        /** On a phone that never reports link settings, wait this long after asking and carry on. */
        private const val SLOW_BLIND_MS = 3_000L
        /** If the link still reports fast after this long, send anyway: a failed check starts over on the normal link. */
        private const val SLOW_GIVE_UP_MS = 12_000L
        /** The first block also erases the staging area, which takes the ring a moment. */
        private const val STATUS_TIMEOUT_MS = 20_000L
        private const val RECENT = 6
        private val END = byteArrayOf(0, 0, 0, 0xFE.toByte())
        /**
         * Whole transfers before giving up, when the ring goes quiet at its check. The ring does nothing else for about
         * a second while it checks the image, and on some phones the Bluetooth link doesn't survive that: seen on rings
         * running 1.219, where a second or third go got through. Sending again is safe, nothing is installed before
         * the reboot command.
         */
        private const val SEND_TRIES = 3
    }

    private var gatt: BluetoothGatt? = null
    private var chars = emptyMap<Suota.Target, BluetoothGattCharacteristic>()
    private var run: SuotaRun? = null
    private var image: FirmwareImage? = null
    private var address = ""
    private var tries = 0
    /** Bumped by every finished operation: a timer carrying an older token has nothing left to time. */
    private var token = 0
    private var ended = true
    private var busyRetries = 0
    private val recent = ArrayDeque<FirmwareUpdate.Packet>()
    private var lastSampleBytes = 0
    private var smoothed = 0f
    private val history = ArrayList<Float>()
    /** When the end command went out, to log how long the ring's check took (0: not sent). */
    private var endSentAt = 0L
    private var endAcked = false
    private var sends = 0
    private var slowed = false
    /** The link's interval as the phone last reported it, in units of 1.25 ms; 0 until it reports one. */
    private var linkInterval = 0

    val active: Boolean get() = !ended

    fun start(address: String, image: FirmwareImage) {
        if (!ended) return
        ended = false
        this.address = address; this.image = image
        run = SuotaRun(Suota.plan(image))
        tries = 0; recent.clear(); history.clear(); lastSampleBytes = 0; smoothed = 0f; endSentAt = 0; endAcked = false; sends = 1; slowed = false
        val r = run!!
        publish { it.copy(phase = FirmwareUpdate.Phase.CONNECTING, to = image.label, totalBytes = r.totalBytes, totalPackets = r.totalPackets,
            sentBytes = 0, sentPackets = 0, speed = 0f, speedHistory = emptyList(), recent = emptyList(),
            startedAtMs = SystemClock.elapsedRealtime(), elapsedMs = 0, message = "Connecting to the ring's update service") }
        log("Firmware update: sending ${image.label} (${image.bytes.size} bytes) to $address")
        connect()
        handler.post(sampler)
    }

    /** Stops before the ring is told to install; after that there is nothing to cancel. */
    fun cancel() {
        val r = run ?: return
        if (ended || r.rebootSent) return
        abortOnRing()
        finish(false, FirmwareUpdate.Phase.CANCELLED, "Stopped. The ring keeps the firmware it had.")
    }
    /**
     * Ends an update that can't go on because Panko itself failed ([why], in plain words). Like [cancel], it does
     * nothing once the ring has been told to install.
     */
    fun abort(why: String) {
        if (ended || run?.rebootSent == true) return
        abortOnRing()
        fail("$why Nothing was installed: the ring keeps the firmware it had.")
    }

    // ---- connection ---------------------------------------------------------------------------

    private fun connect() {
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (adapter?.isEnabled != true) { fail("Bluetooth is off."); return }
        tries++
        val dev = try { adapter.getRemoteDevice(address) } catch (e: IllegalArgumentException) { fail("The ring's address is wrong."); return }
        gatt = try { dev.connectGatt(ctx, false, callback, android.bluetooth.BluetoothDevice.TRANSPORT_LE) } catch (e: SecurityException) { null }
        if (gatt == null) { fail("Panko isn't allowed to use Bluetooth."); return }
        val t = ++token
        handler.postDelayed({ if (t == token && !ended && chars.isEmpty()) retryConnect("The ring didn't answer") }, CONNECT_TIMEOUT_MS)
    }

    private fun retryConnect(why: String) {
        closeGatt()
        if (tries >= CONNECT_TRIES) { fail("$why. Is it nearby and not on another phone?"); return }
        log("Firmware update: $why, trying again")
        handler.postDelayed({ if (!ended) connect() }, 1500)
    }

    private fun closeGatt() {
        chars = emptyMap()
        gatt?.let { try { it.disconnect(); it.close() } catch (_: Exception) {} }
        gatt = null
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) = handler.post {
            if (g != gatt || ended) return@post
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                linkInterval = 0
                // the fast link for the first try only: a transfer that failed at the ring's check goes again on the normal one
                if (sends <= 1) g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                handler.postDelayed({ if (g == gatt) g.discoverServices() }, 300)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                when {
                    run?.rebootSent == true -> finish(true, FirmwareUpdate.Phase.RESTARTING, "The ring is installing ${image?.label} and restarting")
                    chars.isEmpty() -> retryConnect("The link dropped while connecting (status $status)")
                    atCheck() -> sendAgain("The link to the ring dropped while the ring was checking the file")
                    else -> fail("The link to the ring dropped. Nothing was installed: the ring keeps the firmware it had.")
                }
            }
        }.let {}

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = handler.post {
            if (g != gatt || ended) return@post
            val svc = g.getService(SERVICE)
            if (status != BluetoothGatt.GATT_SUCCESS || svc == null) { retryConnect("The ring's update service wasn't found"); return@post }
            val found = mapOf(Suota.Target.MEM_DEV to MEM_DEV, Suota.Target.GPIO_MAP to GPIO_MAP,
                Suota.Target.PATCH_LEN to PATCH_LEN, Suota.Target.PATCH_DATA to PATCH_DATA)
                .mapValues { svc.getCharacteristic(it.value) }
            val st = svc.getCharacteristic(STATUS)
            if (found.values.any { it == null } || st == null) { fail("The ring's update service is incomplete."); return@post }
            @Suppress("UNCHECKED_CAST")
            chars = found as Map<Suota.Target, BluetoothGattCharacteristic>
            // the ring answers every step on the status characteristic: listen first
            g.setCharacteristicNotification(st, true)
            val d = st.getDescriptor(BleTransport.CCCD) ?: run { fail("The ring's update service can't notify."); return@post }
            val v = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            val ok = if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, v) == android.bluetooth.BluetoothStatusCodes.SUCCESS
                else @Suppress("DEPRECATION") run { d.value = v; g.writeDescriptor(d) }
            if (!ok) { fail("Couldn't listen to the ring's update service."); return@post }
            ++token
        }.let {}

        /**
         * Android calls this with the link's settings whenever they change. It is not in the public SDK, so it can't
         * be marked as an override; the system finds it by name, which is why it must be kept as it is.
         */
        @Suppress("unused") @androidx.annotation.Keep
        fun onConnectionUpdated(g: BluetoothGatt, interval: Int, latency: Int, timeout: Int, status: Int) {
            handler.post { if (g == gatt && !ended && status == BluetoothGatt.GATT_SUCCESS) linkInterval = interval }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = handler.post {
            if (g != gatt || ended) return@post
            if (status != BluetoothGatt.GATT_SUCCESS) { fail("Couldn't listen to the ring's update service (status $status)."); return@post }
            publish { it.copy(phase = FirmwareUpdate.Phase.SENDING, message = "Sending ${image?.label}") }
            step()
        }.let {}

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = handler.post {
            if (g != gatt || ended) return@post
            ++token
            if (endSentAt != 0L && run?.rebootSent == false && c.uuid == MEM_DEV && !endAcked) {
                endAcked = true
                val ms = SystemClock.elapsedRealtime() - endSentAt
                if (status == BluetoothGatt.GATT_SUCCESS) log("Firmware update: the ring acknowledged the end command after $ms ms")
                else {
                    // the phone gave up on the write: the link went while the ring was checking (133 and 147 are link losses)
                    log("Firmware update: the end command got no answer, the phone reported status $status after $ms ms")
                    sendAgain("The link to the ring dropped while the ring was checking the file")
                    return@post
                }
            }
            run?.written(status == BluetoothGatt.GATT_SUCCESS)
            step()
        }.let {}

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            val code = value.firstOrNull()?.toInt()?.and(0xFF) ?: return
            handler.post { if (g == gatt && !ended && c.uuid == STATUS) onStatus(code) }
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION") val code = c.value?.firstOrNull()?.toInt()?.and(0xFF) ?: return
            handler.post { if (g == gatt && !ended && c.uuid == STATUS) onStatus(code) }
        }
    }

    private fun onStatus(code: Int) {
        val r = run ?: return
        r.status(code)
        // an Expect waiting on this answer can move on now; a write in flight moves on from its own callback
        if (waiting) { waiting = false; ++token; step() }
    }

    // ---- the transfer -------------------------------------------------------------------------

    private var waiting = false

    private fun step() {
        val r = run ?: return
        if (ended) return
        when (val n = r.next()) {
            is SuotaRun.Next.Write -> write(n.step)
            is SuotaRun.Next.Await -> {
                waiting = true
                if (n.step.status == Suota.ST_OK && r.sentBytes == r.totalBytes)
                    publish { it.copy(phase = FirmwareUpdate.Phase.CHECKING, message = "The ring is checking the image") }
                val t = ++token
                handler.postDelayed({ if (t == token && waiting && !ended) {
                    if (atCheck()) sendAgain("The ring didn't say whether the file passed its check")
                    else fail("The ring stopped answering (waiting to ${n.step.what}). Nothing was installed.")
                } }, STATUS_TIMEOUT_MS)
            }
            // the reboot command went out; the ring drops the link to install, which ends this through the callback
            SuotaRun.Next.Done -> {
                publish { it.copy(phase = FirmwareUpdate.Phase.RESTARTING, message = "The ring is installing ${image?.label} and restarting") }
                val t = ++token
                handler.postDelayed({ if (t == token && !ended) finish(true, FirmwareUpdate.Phase.RESTARTING, "The ring is installing ${image?.label} and restarting") }, 5_000)
            }
            is SuotaRun.Next.Failed -> { abortOnRing(); fail(n.reason + " Nothing was installed: the ring keeps the firmware it had.") }
        }
    }

    private fun write(s: Suota.Step.Write) {
        val g = gatt ?: return
        val c = chars[s.char] ?: return
        if (!slowed && s.char == Suota.Target.MEM_DEV && s.value.contentEquals(END)) { slowThenEnd(g, s); return }
        val type = if (s.noResponse) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        val ok = try {
            if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, s.value, type) == android.bluetooth.BluetoothStatusCodes.SUCCESS
            else @Suppress("DEPRECATION") run { c.writeType = type; c.value = s.value; g.writeCharacteristic(c) }
        } catch (_: SecurityException) { false }
        if (!ok) {
            // the stack's queue is full for a moment: try the same write again shortly
            if (busyRetries++ < 100) { handler.postDelayed({ if (!ended) write(s) }, 15); return }
            fail("The phone couldn't keep sending to the ring. Nothing was installed.")
            return
        }
        busyRetries = 0
        val isEnd = s.char == Suota.Target.MEM_DEV && s.value.contentEquals(END)
        if (isEnd) {
            endSentAt = SystemClock.elapsedRealtime(); endAcked = false
            publish { it.copy(phase = FirmwareUpdate.Phase.CHECKING, message = "The ring is checking the image") }
        }
        if (s.dataBytes > 0) {
            val r = run!!
            recent.addLast(FirmwareUpdate.Packet(r.sentPackets + 1, r.sentBytes, s.value.joinToString(" ") { "%02x".format(it) }))
            while (recent.size > RECENT) recent.removeFirst()
        }
        val t = ++token
        handler.postDelayed({ if (t == token && !ended) {
            if (run?.let { it.totalBytes == it.sentBytes } == true && s.value.contentEquals(byteArrayOf(0, 0, 0, 0xFD.toByte()))) {
                run?.written(true); step()           // the reboot write's answer can be lost as the ring drops the link
            } else if (isEnd) sendAgain("The ring didn't finish checking the file in ${END_TIMEOUT_MS / 1000} seconds")
            else fail("The ring stopped taking data. Nothing was installed.")
        } }, if (isEnd) END_TIMEOUT_MS else WRITE_TIMEOUT_MS)
    }

    /**
     * The ring stops serving Bluetooth for about a second while it checks the file. On the fast link used for sending,
     * the radio events that pile up in that second use up the ring's Bluetooth memory and restart it (measured: every
     * time at 15 ms, never at 43.75 ms or slower). So before the end command: ask for the slow link, wait until the
     * phone reports the link really slowed (a request can be ignored), let it settle, and only then send.
     */
    private fun slowThenEnd(g: BluetoothGatt, s: Suota.Step.Write) {
        slowed = true
        publish { it.copy(phase = FirmwareUpdate.Phase.CHECKING, message = "Getting the ring ready to check the image") }
        log("Firmware update: everything sent; slowing the link before the ring's check (interval now ${intervalText()})")
        val t = ++token
        val began = SystemClock.elapsedRealtime()
        var asked = 0L
        fun send(why: String) {
            log("Firmware update: $why (interval ${intervalText()}); sending the end command")
            handler.postDelayed({ if (t == token && !ended && g == gatt) write(s) }, SLOW_SETTLE_MS)
        }
        fun poll() {
            if (t != token || ended || g != gatt) return
            val now = SystemClock.elapsedRealtime()
            val waited = now - began
            when {
                linkInterval >= SLOW_INTERVAL -> send("the link slowed after $waited ms")
                // this phone never reports its link settings: a fixed wait is the best there is
                linkInterval == 0 && waited >= SLOW_BLIND_MS -> send("the phone doesn't report the link's speed, waited $waited ms")
                waited >= SLOW_GIVE_UP_MS -> send("the link didn't slow in $waited ms")
                else -> {
                    if (asked == 0L || now - asked >= SLOW_ASK_EVERY_MS) {
                        asked = now
                        try { g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER) } catch (_: SecurityException) {}
                    }
                    handler.postDelayed({ poll() }, 250)
                }
            }
        }
        poll()
    }

    private fun intervalText(): String = if (linkInterval == 0) "not reported" else "%.2f ms".format(java.util.Locale.US, linkInterval * 1.25)

    /** Every byte went out and the ring hasn't been told to install: the ring is checking, or about to. */
    private fun atCheck(): Boolean = run?.let { it.totalBytes > 0 && it.sentBytes == it.totalBytes && !it.rebootSent } == true

    /**
     * The transfer got as far as the ring's check and went quiet there: start over on a fresh link, up to [SEND_TRIES]
     * transfers in all. The ring dropped what it staged when the link went (or is told to here).
     */
    private fun sendAgain(why: String) {
        val img = image
        if (ended || img == null) return
        if (sends >= SEND_TRIES) { abortOnRing(); fail("$why, $sends times in a row. Nothing was installed: the ring keeps the firmware it had. " +
            "Put the ring on its charger next to the phone, turn the phone's Bluetooth off and on, and try again."); return }
        sends++
        log("Firmware update: $why; sending again (attempt $sends of $SEND_TRIES)")
        abortOnRing()
        waiting = false; ++token; busyRetries = 0; endSentAt = 0; endAcked = false; slowed = false
        val g = gatt
        gatt = null; chars = emptyMap()
        if (g != null) handler.postDelayed({ try { g.disconnect(); g.close() } catch (_: Exception) {} }, 300)
        run = SuotaRun(Suota.plan(img))
        tries = 0; recent.clear(); lastSampleBytes = 0
        publish { it.copy(phase = FirmwareUpdate.Phase.CONNECTING, sentBytes = 0, sentPackets = 0, recent = emptyList(),
            message = "$why. Nothing was installed. Sending it again (attempt $sends of $SEND_TRIES)") }
        // give the ring time to notice the link is gone and start advertising again
        handler.postDelayed({ if (!ended && gatt == null) connect() }, 4_000)
    }

    /** Tells the ring to drop what it staged (best effort: the ring drops it anyway when the link ends). */
    private fun abortOnRing() {
        val g = gatt ?: return
        val c = chars[Suota.Target.MEM_DEV] ?: return
        try {
            if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, Suota.abortValue(), BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
            else @Suppress("DEPRECATION") run { c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT; c.value = Suota.abortValue(); g.writeCharacteristic(c) }
        } catch (_: Exception) {}
    }

    private val sampler = object : Runnable {
        override fun run() {
            if (ended) return
            val r = run ?: return
            val bytes = r.sentBytes
            val now = (bytes - lastSampleBytes) * 1000f / FirmwareUpdate.SAMPLE_MS
            lastSampleBytes = bytes
            smoothed = if (history.isEmpty()) now else smoothed * 0.7f + now * 0.3f
            if (r.sentBytes > 0 || history.isNotEmpty()) history += smoothed
            val snapshot = history.toList()
            val packets = recent.toList()
            publish { it.copy(sentBytes = bytes, sentPackets = r.sentPackets, speed = smoothed, speedHistory = snapshot,
                recent = packets, elapsedMs = SystemClock.elapsedRealtime() - it.startedAtMs) }
            handler.postDelayed(this, FirmwareUpdate.SAMPLE_MS)
        }
    }

    // ---- the end ------------------------------------------------------------------------------

    private fun fail(reason: String) = finish(false, FirmwareUpdate.Phase.FAILED, reason)

    private fun finish(installing: Boolean, phase: FirmwareUpdate.Phase, message: String) {
        if (ended) return
        ended = true; waiting = false; ++token
        handler.removeCallbacks(sampler)
        // let the abort write (if any) reach the ring before the link closes
        val g = gatt
        gatt = null; chars = emptyMap()
        if (g != null) handler.postDelayed({ try { g.disconnect(); g.close() } catch (_: Exception) {} }, if (installing) 0 else 300)
        val r = run
        publish { it.copy(phase = phase, message = message, sentBytes = r?.sentBytes ?: it.sentBytes, sentPackets = r?.sentPackets ?: it.sentPackets,
            elapsedMs = SystemClock.elapsedRealtime() - it.startedAtMs) }
        log("Firmware update: $message")
        onEnd(installing)
    }
}
