package com.huashanlunjian.glbrender.stage.runtime

/**
 * A yes/no predicate polled once per tick by [StageTimeline.until].
 *
 * Declared in our own package rather than using `java.util.function` so sandboxed script engines can coerce plain
 * functions to it without exposing any JDK interface.
 */
fun interface StageCondition {
    fun test(): Boolean
}

/**
 * Shared tick-driven timeline clock for staging cues and scenes.
 *
 * Designed to advance exactly once per server tick, independent of how many actors exist in the world.
 * Callbacks may schedule, cancel, or clear tasks while executing. Pure JVM, zero Minecraft dependency.
 */
class StageTimeline(private val onError: (Throwable) -> Unit = {}) {
    private class Task(
        val id: Int,
        val group: Int,
        var remaining: Int,
        val period: Int,
        val body: Runnable,
        val condition: StageCondition? = null,
        var pollsLeft: Int = 0,
        val onTimeout: Runnable? = null,
    )

    private val tasks = ArrayList<Task>()
    private var nextId = 1
    private var nextGroup = 1
    private var now = 0L

    /** Ticks elapsed since this timeline started. */
    fun now(): Long = now

    /** Runs [body] once after [ticks] ticks (minimum 1). Returns a handle for [cancel], or `0` at [MAX_TASKS]. */
    fun after(ticks: Int, body: Runnable): Int = schedule(UNGROUPED, ticks, 0, body)

    /** Runs [body] every [ticks] ticks (minimum 1). Returns a handle for [cancel], or `0` at [MAX_TASKS]. */
    fun every(ticks: Int, body: Runnable): Int = schedule(UNGROUPED, ticks, ticks.coerceAtLeast(1), body)

    /**
     * Runs [body] once on the first tick where [condition] holds, polling once per tick starting on the next tick.
     * When [timeoutTicks] > 0 and expires before [condition] holds, drops the wait and runs [onTimeout] if given.
     */
    @JvmOverloads
    fun until(
        condition: StageCondition,
        body: Runnable,
        timeoutTicks: Int = 0,
        onTimeout: Runnable? = null,
    ): Int = schedule(UNGROUPED, 1, 0, body, condition, timeoutTicks.coerceAtLeast(0), onTimeout)

    /** Allocates an independent [StageCueGroup] sharing [now] whose tasks can be cancelled together. */
    fun group(): StageCueGroup = StageCueGroup(this, nextGroup++)

    /** Stops the task behind [handle]; returns true if it was still scheduled. */
    fun cancel(handle: Int): Boolean {
        val index = tasks.indexOfFirst { it.id == handle }
        if (index < 0) return false
        tasks.removeAt(index)
        return true
    }

    /** Drops every scheduled task across all groups and ungrouped entries; safe during [tick]. */
    fun clear() {
        tasks.clear()
    }

    /** Number of currently pending tasks. */
    val size: Int
        get() = tasks.size

    /** Advances the clock by one tick and executes all due tasks. */
    fun tick() {
        now++
        if (tasks.isEmpty()) return
        for (task in tasks.toList()) {
            if (task !in tasks) continue
            if (--task.remaining > 0) continue
            if (task.condition != null) {
                tickPoll(task)
                continue
            }
            task.remaining = task.period
            if (task.period == 0) tasks.remove(task)
            runBody(task, task.body)
        }
    }

    private fun tickPoll(task: Task) {
        val condition = task.condition ?: return
        val met = try {
            condition.test()
        } catch (t: Throwable) {
            tasks.remove(task)
            onError(t)
            return
        }
        if (met) {
            tasks.remove(task)
            runBody(task, task.body)
            return
        }
        if (task.pollsLeft > 0 && --task.pollsLeft == 0) {
            tasks.remove(task)
            task.onTimeout?.let { runBody(task, it) }
            return
        }
        task.remaining = 1
    }

    private fun runBody(task: Task, body: Runnable) {
        try {
            body.run()
        } catch (t: Throwable) {
            tasks.remove(task)
            onError(t)
        }
    }

    internal fun schedule(
        group: Int,
        delay: Int,
        period: Int,
        body: Runnable,
        condition: StageCondition? = null,
        pollsLeft: Int = 0,
        onTimeout: Runnable? = null,
    ): Int {
        if (tasks.size >= MAX_TASKS) return 0
        val task = Task(nextId++, group, delay.coerceAtLeast(1), period, body, condition, pollsLeft, onTimeout)
        tasks += task
        return task.id
    }

    internal fun cancelGroup(group: Int) {
        tasks.removeAll { it.group == group }
    }

    internal fun hasTasksIn(group: Int): Boolean = tasks.any { it.group == group }

    companion object {
        const val MAX_TASKS = 2048
        private const val UNGROUPED = 0
    }
}

/**
 * One isolated group of cues on a shared [StageTimeline]; [stop] drops only this group's pending cues.
 */
class StageCueGroup internal constructor(
    private val timeline: StageTimeline,
    private val group: Int,
) {
    fun now(): Long = timeline.now()

    fun after(ticks: Int, body: Runnable): Int = timeline.schedule(group, ticks, 0, body)

    fun every(ticks: Int, body: Runnable): Int = timeline.schedule(group, ticks, ticks.coerceAtLeast(1), body)

    @JvmOverloads
    fun until(
        condition: StageCondition,
        body: Runnable,
        timeoutTicks: Int = 0,
        onTimeout: Runnable? = null,
    ): Int = timeline.schedule(group, 1, 0, body, condition, timeoutTicks.coerceAtLeast(0), onTimeout)

    fun cancel(handle: Int): Boolean = timeline.cancel(handle)

    fun stop() {
        timeline.cancelGroup(group)
    }

    fun isPlaying(): Boolean = timeline.hasTasksIn(group)
}
