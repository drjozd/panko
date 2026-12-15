package panko.core

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The morning brief: one notification once last night is in. Sleep (score and time asleep), Ready, the night's lowest
 * heart rate and heart-rate variability against your usual, the 7-night variability status, today's caffeine cut-off
 * when you log caffeine, and a one-line verdict. The strong-signals warning ([MorningNote]) leads it when there is one.
 *
 * Built from plain values so the wording can be tested without a phone; the app fills [Input] from its own analysis.
 */
object MorningBrief {
    /** Lowest heart rate within this many bpm of usual reads "about usual". */
    const val HR_SAME_BPM = 2
    /** Variability within this share of usual reads "about usual". */
    const val HRV_SAME_FRAC = 0.08

    data class Input(
        val sleepScore: Int?,
        val asleepMin: Int?,
        val ready: Int? = null,
        /** Ready's baseline is still being learned: the score is shown, the verdict leans on sleep. */
        val readyLearning: Boolean = false,
        val lowestHr: Int? = null,
        val usualLowestHr: Double? = null,
        val hrvMs: Int? = null,
        val usualHrvMs: Double? = null,
        val hrvStatus: HrvStatus.Status? = null,
        /** Latest time (minute of day) for one more usual drink; null with no caffeine logged. */
        val caffeineCutoffMin: Int? = null,
        /** Caffeine logged and what's in you already reaches bedtime over the limit. */
        val caffeineFull: Boolean = false,
        /** The morning note, when last night's signals were strong either way. */
        val note: MorningNote.Note? = null,
        /** One thing to do today ([DailyAdvice]), as a line. */
        val advice: String? = null,
    )

    data class Brief(
        val title: String,
        /** One fact per line, the warning first when there is one. */
        val lines: List<String>,
        val verdict: String,
        /** Strong signs of strain overnight. */
        val strain: Boolean,
    ) {
        val text: String get() = (lines + verdict).joinToString("\n")
    }

    /** Null without a night to speak of. */
    fun compose(i: Input): Brief? {
        if (i.sleepScore == null && i.asleepMin == null) return null
        val strain = i.note != null && !i.note.primed
        val head = listOfNotNull(
            i.asleepMin?.let { "Slept ${SleepScorer.formatDuration(it)}" },
            i.sleepScore?.let { "sleep $it" },
            i.ready?.let { if (i.readyLearning) "Ready $it (learning)" else "Ready $it" },
        ).joinToString(" · ")
        val lines = ArrayList<String>()
        if (strain) lines += "${i.note!!.title}: ${i.note.text}"
        val body = listOfNotNull(lowestLine(i.lowestHr, i.usualLowestHr), hrvLine(i.hrvMs, i.usualHrvMs)).joinToString(". ")
        if (body.isNotEmpty()) lines += "$body."
        i.hrvStatus?.let { lines += "Variability this week: ${it.label.lowercase()}." }
        caffeineLine(i.caffeineCutoffMin, i.caffeineFull)?.let { lines += it }
        i.advice?.let { lines += "Today: $it" }
        return Brief(head, lines, verdict(i.ready, i.readyLearning, i.sleepScore, strain, i.note?.primed == true), strain)
    }

    fun lowestLine(hr: Int?, usual: Double?): String? {
        hr ?: return null
        val u = usual?.roundToInt() ?: return "Lowest heart rate $hr bpm"
        val d = hr - u
        val vs = when {
            abs(d) <= HR_SAME_BPM -> "about usual"
            d < 0 -> "${-d} below usual"
            else -> "$d above usual"
        }
        return "Lowest heart rate $hr bpm, $vs"
    }

    fun hrvLine(ms: Int?, usual: Double?): String? {
        ms ?: return null
        if (usual == null || usual <= 0) return "Variability $ms ms"
        val f = (ms - usual) / usual
        val vs = when {
            abs(f) <= HRV_SAME_FRAC -> "about usual"
            f > 0 -> "${(f * 100).roundToInt()}% above usual"
            else -> "${(-f * 100).roundToInt()}% below usual"
        }
        return "Variability $ms ms, $vs"
    }

    fun caffeineLine(cutoffMin: Int?, full: Boolean): String? = when {
        full -> "Caffeine: what you've had already reaches bedtime; better none today."
        cutoffMin != null -> "Caffeine: last cup by ${"%02d:%02d".format(cutoffMin / 60 % 24, cutoffMin % 60)} for a clean bedtime."
        else -> null
    }

    /** One plain line on what the morning suggests. */
    fun verdict(ready: Int?, readyLearning: Boolean, sleepScore: Int?, strain: Boolean = false, primed: Boolean = false): String {
        if (strain) return "Signs of strain: an easier day would be wise."
        if (primed) return "A good day to go for it."
        if (ready != null && !readyLearning) return when {
            ready >= 85 -> "Well recovered: a good day for something hard."
            ready >= 70 -> "A steady day: go as planned."
            ready >= 60 -> "Go a little easier today."
            else -> "Take it easy today and get to bed on time."
        }
        return when {
            sleepScore == null -> "Have a good day."
            sleepScore >= 80 -> "A good night: go as planned."
            sleepScore >= 60 -> "An ordinary night."
            else -> "A short or broken night: go easy and get to bed on time."
        }
    }
}
