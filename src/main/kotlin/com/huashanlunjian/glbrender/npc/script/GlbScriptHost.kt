package com.huashanlunjian.glbrender.npc.script

import java.io.PrintWriter
import java.io.Writer
import javax.script.Invocable
import javax.script.ScriptEngine

/**
 * One loaded script file and the engine that runs it. Deliberately free of Minecraft types so it can be exercised
 * without a game (see `scriptSelfTest`).
 *
 * The source is evaluated once; every event afterwards is a call to a global function of the same name, mirroring
 * CustomNPCs' convention (`function interact(event) { ... }`). A missing function is remembered so the next event does
 * not pay for the lookup again, and the first real failure latches [errored] so a broken script cannot spam the log
 * every tick.
 *
 * Each host owns one [stage] timeline, bound into its engine as the global `stage` before evaluation, so a scene's
 * scheduled beats run once per server tick no matter how many NPCs the script serves. [bindings] are globals supplied
 * by the caller — [GlbNpcScripts] passes `cast`, the actor registry — and are bound the same way, before evaluation.
 *
 * Not thread-safe: scripts run on the server thread only.
 */
class GlbScriptHost(
    val name: String,
    private val engine: ScriptEngine?,
    private val sources: List<String>,
    private val bindings: Map<String, Any> = emptyMap(),
    private val sink: (String) -> Unit = {},
) {
    private val missing = HashSet<String>()
    private val recent = ArrayDeque<String>()
    private val pendingOutput = StringBuilder()
    private val captured = object : Writer() {
        override fun write(buffer: CharArray, offset: Int, length: Int) {
            for (index in offset until offset + length) {
                when (val value = buffer[index]) {
                    '\r', '\n' -> drain()
                    else -> pendingOutput.append(value)
                }
            }
        }
        override fun flush() = Unit
        override fun close() { drain() }
    }
    private var evaluated = false

    /** This script's shared timeline clock (`stage` in script). Ticked by [GlbNpcScripts.serverTick]. */
    val stage: GlbScriptStage = GlbScriptStage { fail(it) }

    /** Set once a script throws outside a missing-function lookup; the host then stops running it. */
    var errored = false
        private set

    fun fire(function: String, event: Any) {
        val engine = engine ?: return
        if (errored || function in missing) return
        if (!evaluated) {
            engine.context.writer = PrintWriter(captured, true)
            engine.context.errorWriter = PrintWriter(captured, true)
            try {
                // Bind the timeline before evaluation so the source can reference `stage` at top level too.
                engine.put("stage", stage)
                for ((key, value) in bindings) engine.put(key, value)
                engine.eval(sources.joinToString("\n"))
                evaluated = true
            } catch (t: Throwable) {
                fail(t)
            }
            drain()
            if (errored) return
        }
        try {
            (engine as Invocable).invokeFunction(function, event)
        } catch (t: Throwable) {
            if (isMissingFunction(t)) missing += function else fail(t)
        } finally {
            drain()
        }
    }

    /** The last [MAX_LOG] lines the script printed, oldest first. */
    fun console(): List<String> = recent.toList()

    /**
     * Advances the timeline clock by one tick and flushes whatever its callbacks printed, so `print` inside a
     * scheduled beat shows up in the console at that beat instead of waiting for the script's next event.
     */
    fun tickStage() {
        stage.tick()
        drain()
    }

    private fun fail(t: Throwable) {
        errored = true
        sink("script $name failed: ${t.message ?: t::class.java.name}")
    }

    // Complete lines must reach observers before the script executes its next command.
    private fun drain() {
        val line = pendingOutput.toString()
        pendingOutput.setLength(0)
        if (line.isBlank()) return
        if (recent.size == MAX_LOG) recent.removeFirst()
        recent.addLast(line)
        sink(line)
    }

    private fun isMissingFunction(t: Throwable): Boolean =
        generateSequence(t) { it.cause }.any { it is NoSuchMethodException }

    private companion object {
        const val MAX_LOG = 50
    }
}
