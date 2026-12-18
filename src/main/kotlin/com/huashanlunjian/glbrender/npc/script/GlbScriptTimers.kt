package com.huashanlunjian.glbrender.npc.script

import com.huashanlunjian.glbrender.stage.runtime.ActorTimerTable

/**
 * Compatibility facade over [ActorTimerTable].
 * Retained under `npc.script` so existing tests and references continue to compile without change.
 */
class GlbScriptTimers(private val delegate: ActorTimerTable = ActorTimerTable()) {
    val size: Int get() = delegate.size

    fun running(id: String): Boolean = delegate.running(id)

    fun start(id: String, ticks: Int, repeat: Boolean): Boolean = delegate.start(id, ticks, repeat)

    fun stop(id: String) = delegate.stop(id)

    fun advance(): List<String> = delegate.advance()

    fun clear() = delegate.clear()

    companion object {
        const val MAX_TIMERS = ActorTimerTable.MAX_TIMERS
        const val MAX_DELAY_TICKS = ActorTimerTable.MAX_DELAY_TICKS
    }
}
