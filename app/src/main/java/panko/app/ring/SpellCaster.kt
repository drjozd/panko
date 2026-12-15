package panko.app.ring

import panko.core.FlickDetector
import panko.core.FlickTuner
import panko.core.PoseEngine
import panko.core.SpellEngine
import panko.core.Vec3

/**
 * The app side of spells, used by [SensorController] while spells are armed (Spells on, gesture control on, a spell
 * switched on whose moves are recognised well enough). Runs the flick detector ([FlickDetector], with the thresholds
 * fitted to your takes) on the 50 Hz stream, feeds its moves, the ring's knocks and the hand's pose to [SpellEngine],
 * and shows each step on the ring's red light.
 *
 * Knock arbitration: a flick jolts the ring hard enough to report a knock. While armed, a knock that comes with a move
 * is the move's, and a knock at rest waits [KNOCK_HOLD_MS] to see whether a move claims it.
 *
 * Panko firmware 1.214+ ([ringMoves]): the ring runs the same detector itself at 100 readings a second and sends its
 * moves (06 03, [onRingMove]); it also holds its own knocks and drops those that were a move's jolt. Knocks are then
 * not held a second time, and the app's detector still reads the stream, but only to hold tilts back while the hand
 * moves (a move arrives from the ring a little after the swing that made it): the moves it finds are ignored.
 */
class SpellCaster(
    private val run: (SpellEngine.Spell) -> Unit,
    /** The red light: [Light.STEP] a short flash, [Light.FIRED] three quick ones, [Light.FAILED] one long. */
    private val light: (Light) -> Unit,
    private val log: (String) -> Unit = {},
) {
    enum class Light { STEP, FIRED, FAILED }
    enum class KnockRoute { TAKEN, HOLD, PASS }

    companion object {
        /** A knock at rest waits this long, while armed, in case it was the start of a flick. */
        const val KNOCK_HOLD_MS = 250L
        /** A knock this close to a move belongs to the move. */
        private const val MOVE_KNOCK_MS = 300L
        /** Tilts are held back this long after a move (the hand swings through poses). */
        private const val AFTER_MOVE_MS = 400L
    }

    private var engine = SpellEngine(emptyList())
    private var fit: FlickTuner.Fit? = null
    private var detector = FlickDetector()
    private var lastMoveAt = Long.MIN_VALUE / 2
    private var pose: PoseEngine.Pose? = null

    /** The ring finds the moves (firmware 1.214+): [onRingMove] instead of the app's detector. */
    var ringMoves = false
        set(v) { if (v != field) { field = v; detector.reset() } }

    /** Something to cast: at least one spell on, and ready. */
    val hasSpells: Boolean get() = !engine.isEmpty
    /** A spell has begun with a quick move: knocks and tilts are its. */
    val active: Boolean get() = engine.active

    /** Loads the spells that are on and whose moves are recognised at 90 % or better. */
    fun configure(spells: List<SpellEngine.Spell>, fit: FlickTuner.Fit?, doubleKnockMs: Int) {
        this.fit = fit
        val usable = spells.filter { it.enabled && it.ready(fit) }
        engine = SpellEngine(usable, doubleKnockMs = doubleKnockMs.toLong())
        detector = FlickDetector(fit?.config ?: FlickDetector.Config(), 50)
    }

    /** Disarmed (spells off, gestures asleep, charger, night…): start clean next time. */
    fun reset() { engine.reset(); detector.reset(); pose = null }

    /**
     * One reading while armed, with the hand's pose (null while it moves). Returns true while tilts must not fire:
     * a spell is under way, or a move is (or just was).
     */
    fun onSample(a: Vec3, t: Long, pose: PoseEngine.Pose?): Boolean {
        this.pose = pose
        // on 1.214+ the ring's 06 03 brings the move; the app's detector only tells that the hand is moving
        val ev = detector.feed(a, t)
        if (!ringMoves && ev != null) move(ev.prim, ev.dir, t)
        handle(engine.onPose(pose, t))
        val moving = if (ringMoves) detector.busy || detector.motionNear(t - MOVE_KNOCK_MS, t) else detector.busy
        return engine.active || moving || t - lastMoveAt < AFTER_MOVE_MS
    }

    /** A move the ring found (06 03): [prim] 1 flick, 2 snap, 3 shake; [dir] 0..5 as [FlickDetector]. */
    fun onRingMove(prim: Int, dir: Int, t: Long) {
        val p = when (prim) { 1 -> FlickDetector.Prim.FLICK; 2 -> FlickDetector.Prim.SNAP; 3 -> FlickDetector.Prim.SHAKE; else -> return }
        move(p, dir, t)
    }

    private fun move(prim: FlickDetector.Prim, dir: Int, t: Long) {
        step(prim, dir)?.let { s -> lastMoveAt = t; handle(engine.onMove(s, t)) }
    }

    /** What to do with a ring knock while armed. */
    fun onKnock(t: Long): KnockRoute {
        if (t - lastMoveAt < MOVE_KNOCK_MS) return KnockRoute.TAKEN
        if (!ringMoves && (detector.busy || detector.motionNear(t - MOVE_KNOCK_MS, t))) return KnockRoute.TAKEN
        val r = engine.onKnock(t)
        handle(r.out)
        if (r.taken) return KnockRoute.TAKEN
        // the ring already held this knock and found no move behind it
        if (ringMoves) return KnockRoute.PASS
        // palm up + knock is the gesture switch: no waiting
        if (engine.inProgress || pose == PoseEngine.Pose.START) return KnockRoute.PASS
        return KnockRoute.HOLD
    }

    /** After [KNOCK_HOLD_MS]: did a move turn up around knock [t]? */
    fun claimed(t: Long): Boolean = detector.busy || detector.motionNear(t - MOVE_KNOCK_MS, t + KNOCK_HOLD_MS) ||
        lastMoveAt in (t - MOVE_KNOCK_MS)..(t + KNOCK_HOLD_MS)

    private fun step(prim: FlickDetector.Prim, dir: Int): SpellEngine.Step? = when (prim) {
        FlickDetector.Prim.FLICK -> fit?.flickLabel(dir)?.flick?.let { SpellEngine.Step.flick(it) }
        FlickDetector.Prim.SNAP -> SpellEngine.Step.SNAP
        FlickDetector.Prim.SHAKE -> SpellEngine.Step.SHAKE
        FlickDetector.Prim.KNOCK -> null
    }

    private fun handle(out: List<SpellEngine.Out>) {
        for (o in out) when (o) {
            is SpellEngine.Out.Step -> if (!o.quiet) light(Light.STEP)
            is SpellEngine.Out.Fired -> { light(Light.FIRED); log("Spell: ${o.spell.name}"); run(o.spell) }
            is SpellEngine.Out.Failed -> if (!o.quiet) { light(Light.FAILED); log("Spell failed: ${o.why}") }
        }
    }
}
