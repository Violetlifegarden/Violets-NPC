package com.huashanlunjian.glbrender.npc.script

/**
 * Per-NPC timer table behind the script `timer` event. Minecraft-free so `scriptSelfTest` can drive it without a game.
 *
 * Timers are runtime-only: a scene's timing restarts with the server (and stops when the NPC dies). Starting an id
 * that is already running restarts it with the new delay/period, which is how a script repeats a one-shot leg.
 *
 * Not thread-safe: advanced only from the server thread.
 */
class GlbScriptTimers {
    private class Timer(val id: String, var remaining: Int, val period: Int)

    private val timers = LinkedHashMap<String, Timer>()

    val size: Int get() = timers.size

    fun running(id: String): Boolean = timers.containsKey(id)

    /**
     * Adds or restarts [id]. When [repeat] is false [ticks] is a one-shot delay; otherwise it is the period, and the
     * timer fires every [ticks] ticks until stopped. Returns false for a blank id, a non-positive delay, or when the
     * table is full and [id] is new.
     */
    fun start(id: String, ticks: Int, repeat: Boolean): Boolean {
        if (id.isEmpty() || ticks <= 0) return false
        if (id !in timers && timers.size >= MAX_TIMERS) return false
        val delay = ticks.coerceAtMost(MAX_DELAY_TICKS)
        timers[id] = Timer(id, delay, if (repeat) delay else 0)
        return true
    }

    fun stop(id: String) {
        timers.remove(id)
    }

    /**
     * Advances every timer by one server tick and returns the ids that elapsed, in start order. A repeating timer is
     * rescheduled before its id is returned, so a `stopTimer` issued from a `timer` handler takes effect next tick.
     */
    fun advance(): List<String> {
        if (timers.isEmpty()) return emptyList()
        var due: MutableList<String>? = null
        val iterator = timers.values.iterator()
        while (iterator.hasNext()) {
            val timer = iterator.next()
            if (--timer.remaining > 0) continue
            if (timer.period > 0) timer.remaining = timer.period else iterator.remove()
            if (due == null) due = ArrayList()
            due.add(timer.id)
        }
        return due ?: emptyList()
    }

    fun clear() {
        timers.clear()
    }

    companion object {
        /** Each timer is kept in the NPC's weak map; the cap only guards against a runaway script. */
        const val MAX_TIMERS = 16

        /** One hour, so a mistyped delay cannot silently schedule a timer for years. */
        const val MAX_DELAY_TICKS = 72_000
    }
}
