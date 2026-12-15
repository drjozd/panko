package panko.core

/**
 * What the motion recorder (Gestures › Spells › Record moves) records: labelled takes of each move, so the flick
 * detector can be fitted to your hand ([FlickTuner]) and, later, the ring's own detector tested on real data.
 *
 * Flicks, the wrist snap and the shake are the new moves spells are made of. Knocks and the held poses are recorded
 * too, as moves that must NOT look like a flick: they measure how often the detector would fire by mistake.
 */
enum class MotionLabel(val id: String, val title: String, val how: String, val kind: Kind, val flick: Flick? = null) {
    FLICK_UP("flick_up", "Flick up", "From rest, flick your fingers up quickly and stop.", Kind.FLICK, Flick.UP),
    FLICK_DOWN("flick_down", "Flick down", "From rest, flick your fingers down quickly and stop.", Kind.FLICK, Flick.DOWN),
    FLICK_LEFT("flick_left", "Flick left", "From rest, flick your hand to the left and stop.", Kind.FLICK, Flick.LEFT),
    FLICK_RIGHT("flick_right", "Flick right", "From rest, flick your hand to the right and stop.", Kind.FLICK, Flick.RIGHT),
    FLICK_FORWARD("flick_forward", "Flick forward", "Push your hand forward sharply, away from you, and stop.", Kind.FLICK, Flick.FORWARD),
    FLICK_BACK("flick_back", "Flick back", "Pull your hand back sharply, towards you, and stop.", Kind.FLICK, Flick.BACK),
    SNAP("snap", "Wrist snap", "A quick out-and-back snap of the wrist, like shaking off a drop of water once.", Kind.SNAP),
    SHAKE("shake", "Shake", "Shake your hand quickly from side to side, two or three times.", Kind.SHAKE),
    KNOCK("knock", "Knock", "Knock the ring once on a table or with your thumb, hand at rest.", Kind.OTHER),
    DOUBLE_KNOCK("double_knock", "Double knock", "Two quick knocks, hand at rest.", Kind.OTHER),
    TILT_LEFT("tilt_left", "Tilt left", "From rest, tilt left and hold, as for gestures.", Kind.OTHER),
    TILT_RIGHT("tilt_right", "Tilt right", "From rest, tilt right and hold, as for gestures.", Kind.OTHER),
    FINGERS_UP("fingers_up", "Fingers up", "From rest, point your fingers up and hold.", Kind.OTHER),
    FINGERS_DOWN("fingers_down", "Fingers down", "From rest, point your fingers down and hold.", Kind.OTHER),
    PALM_UP("palm_up", "Palm up", "From rest, turn your palm up and hold.", Kind.OTHER);

    /** FLICK, SNAP and SHAKE are what spells are made of; OTHER moves must not be taken for one of them. */
    enum class Kind { FLICK, SNAP, SHAKE, OTHER }
    enum class Flick { UP, DOWN, LEFT, RIGHT, FORWARD, BACK }

    val dynamic: Boolean get() = kind != Kind.OTHER

    companion object {
        fun of(id: String?): MotionLabel? = values().firstOrNull { it.id == id }
        fun ofFlick(f: Flick): MotionLabel = values().first { it.flick == f }
        val dynamicLabels: List<MotionLabel> get() = values().filter { it.dynamic }
    }
}

/** One recorded take: accelerometer readings (g) at [hz] readings a second. [id] is the database row, 0 before saving. */
data class MotionTake(val label: MotionLabel, val hz: Int, val samples: List<Vec3>, val recordedMs: Long = 0, val id: Long = 0) {
    val durationMs: Long get() = if (hz <= 0) 0 else samples.size * 1000L / hz

    companion object {
        /** How samples are stored: "x,y,z;x,y,z;…" in g, 3 decimals (the ring reports 1/256 g at best). */
        fun encodeSamples(s: List<Vec3>): String = s.joinToString(";") { "%.3f,%.3f,%.3f".format(java.util.Locale.ROOT, it.x, it.y, it.z) }

        fun decodeSamples(s: String?): List<Vec3> = if (s.isNullOrBlank()) emptyList() else s.split(";").mapNotNull { p ->
            val n = p.split(",").mapNotNull { it.toDoubleOrNull() }
            if (n.size == 3) Vec3(n[0], n[1], n[2]) else null
        }
    }
}

object MotionClip {
    /** The capture window kept per take, and how much of it lies before the move starts. */
    const val WINDOW_MS = 1_500L
    const val PRE_MS = 500L
    /** A reading this far (g) from the hand's average before "Go" marks the start of the move. */
    const val TRIGGER_G = 0.35

    /**
     * Cuts the 1.5 s window out of a longer recording: from [PRE_MS] before the move starts (the first reading after
     * [goIndex] that is [TRIGGER_G] away from the hand at rest before it) to 1 s after. A move that never left rest
     * (a pose held gently) is cut around "Go" instead. Short recordings are returned whole.
     */
    fun window(samples: List<Vec3>, goIndex: Int, hz: Int): List<Vec3> {
        if (samples.isEmpty() || hz <= 0) return samples
        val n = (WINDOW_MS * hz / 1000).toInt()
        if (samples.size <= n) return samples
        val go = goIndex.coerceIn(0, samples.lastIndex)
        val before = samples.subList(0, go.coerceAtLeast(1))
        val rest = before.reduce { a, b -> a + b } * (1.0 / before.size)
        val trigger = (go until samples.size).firstOrNull { (samples[it] - rest).norm() > TRIGGER_G } ?: go
        val pre = (PRE_MS * hz / 1000).toInt()
        val start = (trigger - pre).coerceIn(0, samples.size - n)
        return samples.subList(start, start + n).toList()
    }

    /** All takes as one CSV: one row per reading, with the take's id, label and rate, for sharing or the firmware tests. */
    fun csv(takes: List<MotionTake>): String = buildString {
        append("take,label,hz,recorded_ms,i,t_ms,x_g,y_g,z_g\n")
        for (t in takes) t.samples.forEachIndexed { i, a ->
            append(t.id).append(',').append(t.label.id).append(',').append(t.hz).append(',').append(t.recordedMs).append(',')
            append(i).append(',').append(if (t.hz > 0) i * 1000L / t.hz else 0).append(',')
            append("%.3f,%.3f,%.3f".format(java.util.Locale.ROOT, a.x, a.y, a.z)).append('\n')
        }
    }

    /** Reads [csv] back (the export above). Rows of unknown labels are skipped. */
    fun parseCsv(csv: String): List<MotionTake> {
        val rows = csv.lineSequence().drop(1).filter { it.isNotBlank() }.map { it.split(",") }.filter { it.size >= 9 }
        return rows.groupBy { it[0] }.mapNotNull { (id, r) ->
            val label = MotionLabel.of(r[0][1]) ?: return@mapNotNull null
            MotionTake(label, r[0][2].toIntOrNull() ?: 50, r.sortedBy { it[4].toIntOrNull() ?: 0 }.map { Vec3(it[6].toDouble(), it[7].toDouble(), it[8].toDouble()) },
                r[0][3].toLongOrNull() ?: 0, id.toLongOrNull() ?: 0)
        }
    }
}
