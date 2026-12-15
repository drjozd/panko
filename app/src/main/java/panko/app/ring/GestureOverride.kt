package panko.app.ring

/** One place where a feature can take over ring knocks for a while (alarm ringing, call, camera). Highest priority wins. */
object GestureOverride {
    enum class Kind { KNOCK, DOUBLE_KNOCK, PALM_KNOCK }
    fun interface Handler { fun onGesture(kind: Kind): Boolean }
    private val handlers = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, Handler>>()
    fun push(key: String, priority: Int, handler: Handler) { handlers[key] = priority to handler; changed() }
    fun pop(key: String) { if (handlers.remove(key) != null) changed() }
    fun active(): Boolean = handlers.isNotEmpty()
    fun dispatch(kind: Kind): Boolean = handlers.values.sortedByDescending { it.first }.any { it.second.onGesture(kind) }

    /** Whether [key] is pushed right now. */
    fun has(key: String): Boolean = handlers.containsKey(key)

    /**
     * Told (on any thread) when an override comes or goes, so the ring service can keep the accelerometer on for the
     * palm-up check while one is active. Set by [RingService].
     */
    @Volatile var onChange: (() -> Unit)? = null
    private fun changed() { try { onChange?.invoke() } catch (_: Exception) {} }
}
