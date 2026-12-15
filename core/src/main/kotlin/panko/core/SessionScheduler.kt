package panko.core

/**
 * Decides when history syncs and spot measurements may run, because the ring does one thing at a time: a live
 * measurement sent mid-sync truncates the history stream, and a sync during a measurement interrupts it.
 *
 * Rules: a spot check asked for during a sync waits for the sync; a sync due during a spot check waits for the check;
 * one of each can be waiting, later requests replace them. A spot check that never reports "done" ends at its
 * deadline. Pure state: the service asks, does what it's told, and reports back.
 */
class SessionScheduler(private val spotTimeoutMs: (Spot) -> Long = { if (it == Spot.HEART_RATE) 45_000L else 60_000L }) {
    enum class Spot { HEART_RATE, SPO2 }

    sealed class Decision {
        object StartNow : Decision()
        object Queued : Decision()
        object Busy : Decision()
    }

    var syncing = false; private set
    var spot: Spot? = null; private set
    var spotDeadline = 0L; private set
    var queuedSpot: Spot? = null; private set
    var queuedSync: List<Int>? = null; private set

    /** A spot check was asked for. StartNow: send the start command now (and call nothing else). */
    fun requestSpot(kind: Spot, now: Long): Decision = when {
        spot != null -> Decision.Busy
        syncing -> { queuedSpot = kind; Decision.Queued }
        else -> { begin(kind, now); Decision.StartNow }
    }

    /** A sync was asked for. StartNow: start the pager now. */
    fun requestSync(days: List<Int>): Decision = when {
        syncing -> Decision.Busy
        spot != null -> { queuedSync = days; Decision.Queued }
        else -> { syncing = true; Decision.StartNow }
    }

    /** The pager finished. Returns a spot check to start now, if one was waiting. */
    fun syncFinished(now: Long): Spot? {
        syncing = false
        val k = queuedSpot ?: return null
        queuedSpot = null
        begin(k, now)
        return k
    }

    /** The measurement ended (done, timed out or stopped). Returns days to sync now, if a sync was waiting. */
    fun spotFinished(): List<Int>? {
        spot = null; spotDeadline = 0
        val d = queuedSync ?: return null
        queuedSync = null
        syncing = true
        return d
    }

    /** The running measurement was started again (a long pulse recording): give it a fresh deadline. */
    fun keepSpot(now: Long) { spot?.let { spotDeadline = now + spotTimeoutMs(it) } }

    /** True once the running spot check has passed its deadline without a result. */
    fun spotTimedOut(now: Long): Boolean = spot != null && now > spotDeadline

    /** The link dropped: everything in flight or waiting is gone. */
    fun reset() { syncing = false; spot = null; spotDeadline = 0; queuedSpot = null; queuedSync = null }

    private fun begin(kind: Spot, now: Long) { spot = kind; spotDeadline = now + spotTimeoutMs(kind) }
}

/**
 * How to get the ring back after a drop: a few quick direct attempts (the ring is usually just out of reach for a
 * moment), then hand over to Android's background auto-connect, which waits for the ring without burning battery.
 */
class ReconnectPolicy(private val directAttempts: Int = 3) {
    data class Attempt(val autoConnect: Boolean, val delayBeforeMs: Long, val announce: String?)

    private var attempts = 0

    /** The next attempt to make. [announce] is a log line worth writing (first direct try, switch to waiting). */
    fun next(): Attempt {
        val n = attempts++
        return Attempt(
            autoConnect = n >= directAttempts,
            delayBeforeMs = delayFor(n),
            announce = when (n) { 0 -> "Connecting"; directAttempts -> "Waiting for the ring to come back in range"; else -> null },
        )
    }

    /** How long to wait before the next attempt, without using it up. */
    fun peekDelay(): Long = delayFor(attempts)

    /** Quick direct retries, then a growing wait in the background (a wedged Bluetooth stack mustn't spin). */
    private fun delayFor(n: Int): Long = when {
        n == 0 -> 0
        n <= directAttempts -> 2_000L
        else -> BACKGROUND_DELAYS[(n - directAttempts - 1).coerceAtMost(BACKGROUND_DELAYS.lastIndex)]
    }

    private companion object { val BACKGROUND_DELAYS = longArrayOf(5_000L, 30_000L, 120_000L, 600_000L) }

    /** Connected, or the user asked: start over with quick attempts. */
    fun reset() { attempts = 0 }

    /** The ring was connected and walked away: skip the quick attempts and wait in the background straight away. */
    fun toBackground() { attempts = directAttempts + 1 }
}
