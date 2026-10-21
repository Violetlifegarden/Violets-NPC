package com.huashanlunjian.glbrender.npc.script

import java.io.PrintWriter
import java.io.StringWriter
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
 * Not thread-safe: scripts run on the server thread only.
 */
class GlbScriptHost(
    val name: String,
    private val engine: ScriptEngine?,
    private val sources: List<String>,
    private val sink: (String) -> Unit = {},
) {
    private val missing = HashSet<String>()
    private val captured = StringWriter()
    private val recent = ArrayDeque<String>()
    private var evaluated = false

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

    private fun fail(t: Throwable) {
        errored = true
        sink("script $name failed: ${t.message ?: t::class.java.name}")
    }

    /** Collects everything the engine wrote since the last call (print/console.log, then the error writer). */
    private fun drain() {
        val text = captured.toString()
        captured.buffer.setLength(0)
        if (text.isBlank()) return
        for (line in text.lineSequence()) {
            if (line.isBlank()) continue
            if (recent.size == MAX_LOG) recent.removeFirst()
            recent.addLast(line)
            sink(line)
        }
    }

    private fun isMissingFunction(t: Throwable): Boolean =
        generateSequence(t) { it.cause }.any { it is NoSuchMethodException }

    private companion object {
        const val MAX_LOG = 50
    }
}
