package com.huashanlunjian.glbrender.npc.script

/**
 * The timeline clock of one script, bound into its engine as the global `stage`.
 *
 * A world script's `tick` event fires once per NPC, so with five actors a callback inside it would run five times per
 * tick — the wrong clock for a staged scene. [tick] is driven exactly once per server tick by
 * [GlbNpcScripts.serverTick], so every actor a script schedules with `stage.after(...)` shares the same beats, and
 * `stage.now()` is the common scene time.
 *
 * [after]/[every]/[clear] belong to the whole script. For a scene that can be stopped on its own, take a
 * [scene] handle: its beats are grouped, so `scene.stop()` drops that scene's remaining tasks and leaves everything
 * else on the clock alone.
 *
 * Callbacks are JavaScript functions (Nashorn converts them to [Runnable] at the call site) and always run on the
 * server thread, like every other script event. Scheduling from inside a callback is fine: the new task starts
 * counting on the next tick.
 *
 * Free of Minecraft types so `scriptSelfTest` can exercise the scheduling rules without a game.
 */
class GlbScriptStage(private val onError: (Throwable) -> Unit = {}) {
    private class Task(val id: Int, val group: Int, var remaining: Int, val period: Int, val body: Runnable)

    private val tasks = ArrayList<Task>()
    private var nextId = 1
    private var nextGroup = 1
    private var now = 0L

    /** Ticks elapsed since this script was loaded; the shared clock a scene uses for its beats. */
    fun now(): Long = now

    /**
     * Runs [body] once after [ticks] ticks (minimum 1). Returns a handle for [cancel], or 0 when the task cap is
     * reached.
     */
    fun after(ticks: Int, body: Runnable): Int = schedule(UNGROUPED, ticks, 0, body)

    /**
     * Runs [body] every [ticks] ticks (minimum 1), the first time on the [ticks]-th tick. Returns a handle for
     * [cancel], or 0 when the task cap is reached.
     */
    fun every(ticks: Int, body: Runnable): Int = schedule(UNGROUPED, ticks, ticks.coerceAtLeast(1), body)

    /**
     * A new independent scene timeline on this clock, e.g. `var intro = stage.scene(); intro.after(20, ...)`.
     *
     * Every call returns a fresh handle over its own set of tasks; scenes share [now] but nothing else, so one scene
     * can run while another is stopped. Start a scene from an event that fires exactly once for it (`interact`), not
     * from `init`/`tick`, which a world script receives once per NPC.
     */
    fun scene(): GlbScriptScene = GlbScriptScene(this, nextGroup++)

    /** Stops the task behind [handle]; true when it was still scheduled, false for an unknown or finished handle. */
    fun cancel(handle: Int): Boolean {
        val index = tasks.indexOfFirst { it.id == handle }
        if (index < 0) return false
        tasks.removeAt(index)
        return true
    }

    /** Drops every scheduled task, from every scene and the ungrouped [after]/[every]; safe inside a callback. */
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

    internal fun schedule(group: Int, delay: Int, period: Int, body: Runnable): Int {
        if (tasks.size >= MAX_TASKS) return 0
        val task = Task(nextId++, group, delay.coerceAtLeast(1), period, body)
        tasks += task
        return task.id
    }

    /** Removal is safe during [tick]: it iterates a snapshot and re-checks membership before running a task. */
    internal fun cancelGroup(group: Int) {
        tasks.removeAll { it.group == group }
    }

    internal fun hasTasksIn(group: Int): Boolean = tasks.any { it.group == group }

    companion object {
        /** Mirrors the timer table's cap: a runaway script cannot grow its task list without bound. */
        const val MAX_TASKS = 2048

        /** Tasks scheduled straight on the stage; no scene handle can cancel them as a group. */
        private const val UNGROUPED = 0
    }
}

/**
 * One scene's slice of a script's [GlbScriptStage] clock, created by `stage.scene()`.
 *
 * The handle only groups tasks: [stop] drops the beats this scene still has pending, while tasks scheduled on the
 * parent `stage` and on other scenes keep running. A scene schedules nothing on its own, so it stops "playing" as soon
 * as its last beat has run — a looping beat keeps it playing until [stop] (or [GlbScriptStage.clear]) ends it.
 */
class GlbScriptScene internal constructor(
    private val stage: GlbScriptStage,
    private val group: Int,
) {
    /** Scene time in ticks, shared by every scene of the script. */
    fun now(): Long = stage.now()

    /** Runs [body] once after [ticks] ticks; returns a handle for [cancel], or 0 at the task cap. */
    fun after(ticks: Int, body: Runnable): Int = stage.schedule(group, ticks, 0, body)

    /** Runs [body] every [ticks] ticks; returns a handle for [cancel], or 0 at the task cap. */
    fun every(ticks: Int, body: Runnable): Int = stage.schedule(group, ticks, ticks.coerceAtLeast(1), body)

    /** Stops one task of this scene; true when it was still pending. */
    fun cancel(handle: Int): Boolean = stage.cancel(handle)

    /** Drops every pending task of this scene, ending it without touching the rest of the clock. */
    fun stop() {
        stage.cancelGroup(group)
    }

    /** True while this scene still has a pending beat. */
    fun isPlaying(): Boolean = stage.hasTasksIn(group)
}
