package com.huashanlunjian.glbrender.npc.script

import com.huashanlunjian.glbrender.stage.runtime.StageCondition
import com.huashanlunjian.glbrender.stage.runtime.StageCueGroup
import com.huashanlunjian.glbrender.stage.runtime.StageTimeline

/**
 * Script-facing polling predicate retained for Nashorn SAM coercion (`stage.until(function() { ... }, ...)`).
 */
fun interface GlbScriptCondition {
    fun test(): Boolean
}

/**
 * Script-facing timeline clock (`stage` global), delegating all scheduling logic to [StageTimeline].
 */
class GlbScriptStage(onError: (Throwable) -> Unit = {}) {
    internal val timeline = StageTimeline(onError)

    fun now(): Long = timeline.now()

    fun after(ticks: Int, body: Runnable): Int = timeline.after(ticks, body)

    fun every(ticks: Int, body: Runnable): Int = timeline.every(ticks, body)

    @JvmOverloads
    fun until(
        condition: GlbScriptCondition,
        body: Runnable,
        timeoutTicks: Int = 0,
        onTimeout: Runnable? = null,
    ): Int = timeline.until(StageCondition { condition.test() }, body, timeoutTicks, onTimeout)

    fun scene(): GlbScriptScene = GlbScriptScene(timeline.group())

    fun cancel(handle: Int): Boolean = timeline.cancel(handle)

    fun clear() = timeline.clear()

    val size: Int get() = timeline.size

    fun tick() = timeline.tick()

    companion object {
        const val MAX_TASKS = StageTimeline.MAX_TASKS
    }
}

/**
 * Script-facing scene task group (`stage.scene()`), delegating to [StageCueGroup].
 */
class GlbScriptScene internal constructor(private val group: StageCueGroup) {
    fun now(): Long = group.now()

    fun after(ticks: Int, body: Runnable): Int = group.after(ticks, body)

    fun every(ticks: Int, body: Runnable): Int = group.every(ticks, body)

    @JvmOverloads
    fun until(
        condition: GlbScriptCondition,
        body: Runnable,
        timeoutTicks: Int = 0,
        onTimeout: Runnable? = null,
    ): Int = group.until(StageCondition { condition.test() }, body, timeoutTicks, onTimeout)

    fun cancel(handle: Int): Boolean = group.cancel(handle)

    fun stop() = group.stop()

    fun isPlaying(): Boolean = group.isPlaying()
}
