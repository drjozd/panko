package panko.core

/**
 * Spells: short sequences of moves that run an action (Gestures › Spells). Built on top of tilt + knock, which stay
 * as they are; this only takes over once a spell has clearly begun.
 *
 * Steps are flicks (six directions), a wrist snap, a shake ([FlickDetector], fitted by [FlickTuner]), a knock, a
 * double knock (the ring's own knocks) and a held pose (from [PoseEngine]). Spells are matched with a prefix tree:
 * each step must come within [stepMs] of the last, a wrong step or a pause fails the spell, and a spell fires as soon
 * as its last step lands. So no spell may be the start of another ([problem] refuses it).
 *
 * The conflict rule, so spells never steal everyday gestures: a spell opens with a quick move (flick, snap or shake),
 * or with the palm held up for [openerHoldMs] followed by a flick. Never a bare knock or tilt. While only the palm-up
 * hold has matched, knocks still belong to gestures (palm up + knock stays the on/off switch). Once a quick move has
 * matched and more steps are wanted, the spell is [active]: knocks and tilts belong to it, and a failed spell drops them.
 */
class SpellEngine(spells: List<Spell>, var stepMs: Long = 800, var holdMs: Long = 400, var openerHoldMs: Long = 500,
                  var doubleKnockMs: Long = 600) {

    enum class Kind { FLICK, SNAP, SHAKE, KNOCK, DOUBLE_KNOCK, HOLD }

    data class Step(val kind: Kind, val flick: MotionLabel.Flick? = null, val pose: PoseEngine.Pose? = null) {
        fun encode(): String = when (kind) {
            Kind.FLICK -> "F:${flick!!.name}"
            Kind.HOLD -> "H:${pose!!.name}"
            Kind.SNAP -> "SNAP"
            Kind.SHAKE -> "SHAKE"
            Kind.KNOCK -> "K"
            Kind.DOUBLE_KNOCK -> "KK"
        }

        /** The recorded move this step needs to be recognised well, for the flicks, snap and shake. */
        val motion: MotionLabel? get() = when (kind) {
            Kind.FLICK -> MotionLabel.ofFlick(flick!!)
            Kind.SNAP -> MotionLabel.SNAP
            Kind.SHAKE -> MotionLabel.SHAKE
            else -> null
        }

        val dynamic: Boolean get() = kind == Kind.FLICK || kind == Kind.SNAP || kind == Kind.SHAKE

        /** What the matcher sees: a double knock is a knock and a second knock soon after. */
        internal fun tokens(): List<String> = when (kind) {
            Kind.DOUBLE_KNOCK -> listOf(KNOCK, KNOCK_AGAIN)
            else -> listOf(encode())
        }

        companion object {
            fun flick(f: MotionLabel.Flick) = Step(Kind.FLICK, flick = f)
            fun hold(p: PoseEngine.Pose) = Step(Kind.HOLD, pose = p)
            val SNAP = Step(Kind.SNAP)
            val SHAKE = Step(Kind.SHAKE)
            val KNOCK_STEP = Step(Kind.KNOCK)
            val DOUBLE = Step(Kind.DOUBLE_KNOCK)

            fun decode(s: String): Step? = when {
                s.startsWith("F:") -> MotionLabel.Flick.values().firstOrNull { it.name == s.drop(2) }?.let { flick(it) }
                s.startsWith("H:") -> PoseEngine.Pose.values().firstOrNull { it.name == s.drop(2) }?.let { hold(it) }
                s == "SNAP" -> SNAP
                s == "SHAKE" -> SHAKE
                s == "K" -> KNOCK_STEP
                s == "KK" -> DOUBLE
                else -> null
            }

            /** What the Spellbook offers to pick from. */
            val PALETTE: List<Step> = MotionLabel.Flick.values().map { flick(it) } + listOf(SNAP, SHAKE, KNOCK_STEP, DOUBLE) +
                listOf(PoseEngine.Pose.START, PoseEngine.Pose.LEFT, PoseEngine.Pose.RIGHT, PoseEngine.Pose.UP, PoseEngine.Pose.DOWN).map { hold(it) }
        }
    }

    /** A spell. [action] is an action id (Actions, the remote's keys, presets, automations). */
    data class Spell(val id: String, val name: String, val steps: List<Step>, val action: String, val enabled: Boolean = false) {
        internal val tokens: List<String> get() = steps.flatMap { it.tokens() }
        /** The recorded moves it needs recognised at [FlickTuner.READY_ACCURACY] or better. */
        val motions: List<MotionLabel> get() = steps.mapNotNull { it.motion }.distinct()

        fun ready(fit: FlickTuner.Fit?): Boolean = fit != null && motions.all { fit.ready(it) }
        fun notReady(fit: FlickTuner.Fit?): List<MotionLabel> = motions.filter { fit == null || !fit.ready(it) }
    }

    sealed class Out {
        /** A step landed; [quiet] for the palm-up hold that opens a spell (it's also how palm up + knock begins). */
        data class Step(val depth: Int, val quiet: Boolean = false) : Out()
        data class Fired(val spell: Spell) : Out()
        /** A spell under way failed. [quiet] when only the palm-up hold had matched: that was just a palm up. */
        data class Failed(val why: String, val quiet: Boolean = false) : Out()
    }

    data class KnockResult(val taken: Boolean, val out: List<Out>)

    private class Node(val depth: Int) {
        val children = LinkedHashMap<String, Node>()
        var spell: Spell? = null
    }

    private val root = Node(0)
    private var node = root
    private var lastAt = 0L
    private var lastToken = ""
    private var openerOnly = false
    private var pose: PoseEngine.Pose? = null
    private var poseSince = 0L

    init {
        for (s in spells) {
            var n = root
            for (t in s.tokens) n = n.children.getOrPut(t) { Node(n.depth + 1) }
            n.spell = s
        }
    }

    /** A spell has begun (the palm-up opener counts). */
    val inProgress: Boolean get() = node !== root
    /** A spell has begun with a quick move: knocks and tilts belong to it now. */
    val active: Boolean get() = node !== root && !openerOnly
    val isEmpty: Boolean get() = root.children.isEmpty()

    fun reset() { node = root; openerOnly = false; lastToken = "" }

    /** A flick ("F:UP" …), snap ("SNAP") or shake ("SHAKE") from the detector. */
    fun onMove(step: Step, t: Long): List<Out> {
        val out = tick(t).toMutableList()
        val tok = step.encode()
        if (node !== root) {
            val child = node.children[tok]
            if (child != null) { advance(child, tok, t, out); return out }
            out += Out.Failed("${describe(step)} doesn't continue any spell", quiet = openerOnly)
            reset()
        }
        root.children[tok]?.let { advance(it, tok, t, out) }
        return out
    }

    /** A ring knock. [KnockResult.taken] when it belongs to a spell (and must not run a gesture). */
    fun onKnock(t: Long): KnockResult {
        val out = tick(t).toMutableList()
        if (node === root) return KnockResult(false, out)
        if (openerOnly) { reset(); return KnockResult(false, out) }   // palm up + knock: the gesture switch, not a spell
        val again = lastToken == KNOCK && t - lastAt <= doubleKnockMs
        val tok = if (again && node.children.containsKey(KNOCK_AGAIN)) KNOCK_AGAIN else KNOCK
        val child = node.children[tok]
        if (child != null) advance(child, tok, t, out)
        else { out += Out.Failed("a knock doesn't continue any spell"); reset() }
        return KnockResult(true, out)
    }

    /** The hand's pose now (null while it moves), every reading. Also runs the timeouts. */
    fun onPose(p: PoseEngine.Pose?, t: Long): List<Out> {
        if (p != pose) { pose = p; poseSince = t }
        val out = tick(t).toMutableList()
        if (p == null) return out
        if (openerOnly && p == PoseEngine.Pose.START) { lastAt = t; return out }   // still holding: the wait starts when you let go
        val tok = "H:${p.name}"
        val child = node.children[tok] ?: return out
        val need = if (node === root) openerHoldMs else holdMs
        val from = if (node === root) poseSince else maxOf(poseSince, lastAt)
        if (t - from >= need) {
            if (node === root) openerOnly = true
            advance(child, tok, t, out, quiet = node === root)
        }
        return out
    }

    /** Fails a spell that waited too long for its next step. */
    fun tick(t: Long): List<Out> {
        if (node === root || t - lastAt <= stepMs) return emptyList()
        // a hold the spell wants, begun in time, may finish
        val holding = pose?.let { node.children.containsKey("H:${it.name}") } == true && poseSince <= lastAt + stepMs
        if (holding && t - poseSince <= holdMs + stepMs) return emptyList()
        val quiet = openerOnly
        reset()
        return listOf(Out.Failed("too slow", quiet))
    }

    private fun advance(child: Node, tok: String, t: Long, out: MutableList<Out>, quiet: Boolean = false) {
        node = child; lastAt = t; lastToken = tok
        if (tok != "H:${PoseEngine.Pose.START.name}" || child.depth != 1) openerOnly = false
        val s = child.spell
        if (s != null && child.children.isEmpty()) { out += Out.Fired(s); reset() }
        else out += Out.Step(child.depth, quiet)
    }

    companion object {
        internal const val KNOCK = "K"
        internal const val KNOCK_AGAIN = "K2"
        const val MAX_STEPS = 4

        fun describe(s: Step): String = when (s.kind) {
            Kind.FLICK -> MotionLabel.ofFlick(s.flick!!).title
            Kind.SNAP -> "Snap"
            Kind.SHAKE -> "Shake"
            Kind.KNOCK -> "Knock"
            Kind.DOUBLE_KNOCK -> "Double knock"
            Kind.HOLD -> when (s.pose) {
                PoseEngine.Pose.START -> "Palm up"
                PoseEngine.Pose.LEFT -> "Tilt left"
                PoseEngine.Pose.RIGHT -> "Tilt right"
                PoseEngine.Pose.UP -> "Fingers up"
                PoseEngine.Pose.DOWN -> "Fingers down"
                else -> "Rest"
            }
        }

        fun describe(steps: List<Step>): String = steps.joinToString(", ") { describe(it) }

        /**
         * Why [spell] can't be saved next to [others] (the other spells, on or off), or null. One to four steps; it opens
         * with a flick, snap or shake, or with palm up then a flick; no rest pose; it's not the start of another spell and
         * no other spell is the start of it.
         */
        fun problem(spell: Spell, others: List<Spell>): String? {
            val s = spell.steps
            if (s.isEmpty()) return "Pick at least one move"
            if (s.size > MAX_STEPS) return "At most $MAX_STEPS moves"
            if (s.any { it.kind == Kind.HOLD && it.pose == PoseEngine.Pose.NEUTRAL }) return "Rest can't be a step"
            val first = s[0]
            val opensWell = first.dynamic || (first.kind == Kind.HOLD && first.pose == PoseEngine.Pose.START && s.getOrNull(1)?.kind == Kind.FLICK)
            if (!opensWell) return "A spell starts with a flick, a snap or a shake, or with palm up and then a flick, so it never takes a plain knock or tilt"
            if (spell.name.isBlank()) return "Give it a name"
            val mine = spell.tokens
            for (o in others) {
                if (o.id == spell.id) continue
                val theirs = o.tokens
                val n = minOf(mine.size, theirs.size)
                if (mine.take(n) == theirs.take(n))
                    return if (mine.size == theirs.size) "\"${o.name}\" already uses these moves" else "\"${o.name}\" starts the same way; one would always fire first"
            }
            return null
        }

        /** The spells Panko starts with, all off until their moves are recorded and recognised well. */
        fun defaults(): List<Spell> = listOf(
            Spell("snap", "Play or pause", listOf(Step.SNAP), "media_play_pause"),
            Spell("shake", "Back", listOf(Step.SHAKE), "nav_back"),
            Spell("palm_flick_up", "TV remote on or off", listOf(Step.hold(PoseEngine.Pose.START), Step.flick(MotionLabel.Flick.UP)), "preset_tv_toggle"),
            Spell("flick_down_double", "TV home", listOf(Step.flick(MotionLabel.Flick.DOWN), Step.DOUBLE), "hid_home"),
            Spell("palm_flick_left", "Do Not Disturb on or off", listOf(Step.hold(PoseEngine.Pose.START), Step.flick(MotionLabel.Flick.LEFT)), "dnd_toggle"),
        )

        /** One spell per line: id|name|steps|action|on. */
        fun encode(spells: List<Spell>): String = spells.joinToString("\n") { s ->
            listOf(s.id, s.name.replace("|", "/").replace("\n", " "), s.steps.joinToString(",") { it.encode() }, s.action, if (s.enabled) "1" else "0").joinToString("|")
        }

        fun decode(text: String?): List<Spell>? {
            if (text == null) return null
            return text.lines().filter { it.isNotBlank() }.mapNotNull { line ->
                val f = line.split("|")
                if (f.size < 5) return@mapNotNull null
                val steps = f[2].split(",").filter { it.isNotBlank() }.map { Step.decode(it) ?: return@mapNotNull null }
                Spell(f[0], f[1], steps, f[3], f[4] == "1")
            }
        }
    }
}
