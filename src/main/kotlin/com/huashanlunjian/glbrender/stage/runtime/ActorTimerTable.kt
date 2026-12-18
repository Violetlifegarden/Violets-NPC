package com.huashanlunjian.glbrender.stage.runtime

/**
 * Per-actor runtime timer table (one-shot and repeating tick timers). Pure JVM, zero Minecraft dependency.
 *
 * Starting an id that is already running replaces its delay/period in place, preserving insertion order.
 */
class ActorTimerTable {
    private class Entry(val id: String, var remaining: Int, val period: Int)

    private val entries = LinkedHashMap<String, Entry>()

    val size: Int get() = entries.size

    fun running(id: String): Boolean = entries.containsKey(id)

    /**
     * Adds or restarts [id]. Returns false for a blank id, non-positive delay, or when [MAX_TIMERS] is full
     * and [id] is not already registered.
     */
    fun start(id: String, ticks: Int, repeat: Boolean): Boolean {
        if (id.isEmpty() || ticks <= 0) return false
        if (id !in entries && entries.size >= MAX_TIMERS) return false
        val delay = ticks.coerceAtMost(MAX_DELAY_TICKS)
        entries[id] = Entry(id, delay, if (repeat) delay else 0)
        return true
    }

    fun stop(id: String) {
        entries.remove(id)
    }

    /**
     * Advances every timer by one tick and returns elapsed ids in registration order.
     * Repeating timers are rescheduled before returning so a handler calling [stop] takes effect next tick.
     */
    fun advance(): List<String> {
        if (entries.isEmpty()) return emptyList()
        var due: MutableList<String>? = null
        val iterator = entries.values.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (--entry.remaining > 0) continue
            if (entry.period > 0) entry.remaining = entry.period else iterator.remove()
            if (due == null) due = ArrayList()
            due.add(entry.id)
        }
        return due ?: emptyList()
    }

    fun clear() {
        entries.clear()
    }

    companion object {
        const val MAX_TIMERS = 16
        const val MAX_DELAY_TICKS = 72_000
    }
}
