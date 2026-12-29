package panko.app.ring

import panko.core.PoseEngine
import panko.core.RingEvent
import panko.core.SessionScheduler

/** What the ring is doing right now, for the screens. Immutable; a new copy is published on every change. */
data class LiveRing(
    val link: RingTransport.State = RingTransport.State.IDLE,
    val linkDetail: String = "",
    val battery: Int? = null,
    /** The ring's charge flag: current flowing into the battery. */
    val charging: Boolean = false,
    /** Charged and, as far as Panko can tell, still in its case (the flag goes off when the charger finishes). */
    val docked: Boolean = false,
    val firmware: String? = null,
    val mac: String? = null,
    val features: RingEvent.Features? = null,
    val syncing: Boolean = false,
    val todaySteps: Int? = null,
    val todayMetres: Int? = null,
    val todayKcal: Int? = null,
    /** A spot measurement in progress, or the last result. */
    val spot: Spot? = null,
    val streaming: Boolean = false,
    val sensorHz: Double = 0.0,
    val pose: PoseEngine.Pose? = null,
    val inputOn: Boolean = false,
    /** The roll knob is held ([panko.core.RollDial]): turning the hand sends steps. */
    val dialHeld: Boolean = false,
    val gestureStandby: Boolean = false,
    val lastCommand: PoseEngine.Command? = null,
    val alignInfo: String = "",
    /** The last sync got no step history from the ring (firmware V116 issue). */
    val historyMissing: Boolean = false,
    /** Times in the last few hours the ring dropped its link and came straight back ([panko.core.LinkDrops]). */
    val quickDrops: Int = 0,
    val lastSyncUtc: Long = 0,
    /** When today's step and sleep history last arrived. */
    val lastHistoryUtc: Long = 0,
    /** Bumped whenever new history lands in the database; screens recompute nights when it changes. */
    val dataVersion: Long = 0,
    val serviceError: String? = null,
    /** Link signal strength while finding the ring (dBm), and when it was read (elapsed-realtime ms). */
    val rssi: Int? = null,
    val rssiAtMs: Long = 0,
    /** The ring chip's last temperature reading (°C, firmware V120+) and when it came (UTC seconds). */
    val chipTemp: Double? = null,
    val chipTempAtUtc: Long = 0,
    /** When the ring last ended a reading because it saw no finger (firmware 1.215+, UTC seconds; 0 = not since connecting). */
    val notWornAtUtc: Long = 0,
    /** A workout in progress, or the note left by the last one (saved, or why it did not start). */
    val workout: Workout? = null,
) {
    val connected: Boolean get() = link == RingTransport.State.READY
    /** The ring's firmware number ("00010058V209" → 209), or null before it has said. */
    val firmwareNumber: Int? get() = panko.core.FirmwareImage.ringNumber(firmware)
    /** On the charger: charging, or charged and still in the case. Nobody is wearing it. */
    val onCharger: Boolean get() = charging || docked

    /**
     * [running]: started and not stopped. [recording]: the ring is sending its pulse right now (false while the link is
     * down). [bpm] is the phone's figure ([panko.core.WorkoutHeart]); [held] = carried on from a moment ago; [ringBpm] is
     * what the ring itself says (0 = nothing), shown beside it while the method is being proven.
     */
    data class Workout(val kind: panko.core.Workout.Kind, val startUtc: Long, val running: Boolean, val recording: Boolean, val bpm: Int? = null,
                       val held: Boolean = false, val moving: Boolean = false, val quality: Float = 0f, val ringBpm: Int = 0, val message: String = "",
                       /** The learned method ([panko.core.BeliefHeart]) running beside the current one: its value, whether it is confident, and whether light is on the sensor. */
                       val newBpm: Int? = null, val newSure: Boolean = false, val sun: Boolean = false)

    data class Spot(val kind: SessionScheduler.Spot, val running: Boolean, val value: Int?, val message: String)
}
