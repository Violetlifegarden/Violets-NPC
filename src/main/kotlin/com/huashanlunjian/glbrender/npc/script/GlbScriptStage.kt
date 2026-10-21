package com.huashanlunjian.glbrender.npc.script

/**
 * The timeline clock of one script, bound into its engine as the global `stage`.
 *
 * A world script's `tick` event fires once per NPC, so with five actors a callback inside it would run five times per
 * tick — the wrong clock for a staged scene. [tick] is driven exactly once per server tick by
 * [GlbNpcScripts.serverTick], so every actor a script schedules with `stage.after(...)` shares the same beats, and
 * `stage.now()` is the common scene time.
 *
 * Callbacks are JavaScript functions (Nashorn converts them to [Runnable] at the call site) and always run on the
 * server thread, like every other script event. Scheduling from inside a callback is fine: the new task starts
 * counting on the next tick.
 *
 * Free of Minecraft types so `scriptSelfTest` can exercise the scheduling rules without a game.
 */
class GlbScriptStage(private val onError: (Throwable) -> Unit = {}) {
    private class Task(val id: Int, var remaining: Int, val period: Int, val body: Runnable)

    private val tasks = ArrayList<Task>()
    private var nextId = 1
    private var now = 0L

    /** Ticks elapsed since this script was loaded; the shared clock a scene uses for its beats. */
    fun now(): Long = now

    /**
     * Runs [body] once after [ticks] ticks (minimum 1). Returns a handle for [cancel], or 0 when the task cap is
     * reached.
     */
    fun after(ticks: Int, body: Runnable): Int = schedule(ticks, 0, body)

    /**
     * Runs [body] every [ticks] ticks (minimum 1), the first time on the [ticks]-th tick. Returns a handle for
     * [cancel], or 0 when the task cap is reached.
     */
    fun every(ticks: Int, body: Runnable): Int = schedule(ticks, ticks.coerceAtLeast(1), body)

    /** Stops the task behind [handle]; true when it was still scheduled, false for an unknown or finished handle. */
    fun cancel(handle: Int): Boolean {
        val index = tasks.indexOfFirst { it.id == handle }
        if (index < 0) return false
        tasks.removeAt(index)
        return true
    }

    /** Drops every scheduled task, e.g. when a scene ends; safe to call from inside a callback. */
    fun clear() {
        tasks.clear()
    }

    /** Number of scheduled tasks; used by the self-test, scripts normally do not need it. */
    val size: Int
        get() = tasks.size

    /** Advances the clock by one tick and runs everything due. Called once per server tick. */
    fun tick() {
        now++
        if (tasks.isEmpty()) return
        for (task in tasks.toList()) {
            // The callback of an earlier task may have cancelled this one or cleared the stage.
            if (task !in tasks) continue
            if (--task.remaining > 0) continue
            task.remaining = task.period
            // Remove a one-shot before running it, so a throwing callback can never run twice.
            if (task.period == 0) tasks.remove(task)
            try {
                task.body.run()
            } catch (t: Throwable) {
                // A failed callback is dropped: a repeating one must not throw on every period, and the error is
                // reported once through the host (which latches it off, like an event failure).
                tasks.remove(task)
                onError(t)
            }
        }
    }

    private fun schedule(delay: Int, period: Int, body: Runnable): Int {
        if (tasks.size >= MAX_TASKS) return 0
        val task = Task(nextId++, delay.coerceAtLeast(1), period, body)
        tasks += task
        return task.id
    }

    companion object {
        /** Mirrors the timer table's cap: a runaway script cannot grow its task list without bound. */
        const val MAX_TASKS = 2048
    }
}
