package com.huashanlunjian.glbrender.npc.script

import java.io.Writer
import javax.script.ScriptEngine

internal data class ScriptSource(val filename: String, val code: String)

internal class ScriptProgram(val units: List<ScriptSource>) {
    fun asScript(): String = units.joinToString("\n") { it.code }
}

/**
 * One loaded script unit and the [ScriptRuntimeEngine] executing it. Deliberately free of Minecraft types so it can
 * be exercised without a game (`scriptSelfTest`, `stageSelfTest`).
 *
 * The source is evaluated once; every event afterwards invokes a global function of the same name. Missing functions
 * are cached so repeated ticks pay no lookup cost, and the first real throw latches [errored] off.
 */
class GlbScriptHost internal constructor(
    val name: String,
    private val runtime: ScriptRuntimeEngine?,
    private val program: ScriptProgram,
    private val bindings: Map<String, Any> = emptyMap(),
    private val sink: (String) -> Unit = {},
) {
    /** Legacy fragments are one compilation unit, including cross-fragment function hoisting. */
    constructor(
        name: String,
        runtime: ScriptRuntimeEngine?,
        sources: List<String>,
        bindings: Map<String, Any> = emptyMap(),
        sink: (String) -> Unit = {},
    ) : this(name, runtime, ScriptProgram(listOf(ScriptSource(name, sources.joinToString("\n")))), bindings, sink)

    /** Compatibility constructor accepting a raw JSR-223 [ScriptEngine]. */
    constructor(
        name: String,
        engine: ScriptEngine?,
        sources: List<String>,
        bindings: Map<String, Any> = emptyMap(),
        sink: (String) -> Unit = {},
    ) : this(name, engine?.let { GlbScriptEngines.wrap(it) }, sources, bindings, sink)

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
        override fun close() {
            drain()
        }
    }
    private var evaluated = false
    private var closed = false

    /** This script's shared timeline clock (`stage` in script). Ticked by [GlbNpcScripts.serverTick]. */
    val stage: GlbScriptStage = GlbScriptStage { fail(it) }

    /** Set once a script throws outside a missing-function lookup; the host then stops running it. */
    var errored = false
        private set

    internal fun load(): Boolean {
        val engine = runtime ?: return false
        if (closed || errored) return false
        if (evaluated) return true
        var filename = name
        try {
            engine.setWriters(captured, captured)
            engine.bind("stage", stage)
            for ((key, value) in bindings) engine.bind(key, value)
            for (unit in program.units) {
                filename = unit.filename
                engine.evalNamed(filename, unit.code)
            }
            evaluated = true
        } catch (t: Throwable) {
            fail(t, filename)
        } finally {
            drain()
        }
        return evaluated
    }

    fun fire(function: String, event: Any) {
        val engine = runtime ?: return
        if (function in missing || !load()) return
        try {
            engine.invokeFunction(function, event)
        } catch (t: Throwable) {
            if (engine.isMissingFunction(t)) missing += function else fail(t)
        } finally {
            drain()
        }
    }

    /** The last [MAX_LOG] lines the script printed, oldest first. */
    fun console(): List<String> = recent.toList()

    /** Advances the timeline clock by one tick and flushes any lines printed by its callbacks. */
    fun tickStage() {
        if (closed || errored) return
        stage.tick()
        drain()
    }

    /** Let a running scene hand back camera and actors before the world script list is replaced. */
    internal fun close() {
        if (closed) return
        if (evaluated) fire("__glbSceneUnload", Unit)
        closed = true
        stage.clear()
    }

    private fun fail(t: Throwable, filename: String = name) {
        errored = true
        stage.clear()
        sink("script $filename failed: ${t.message ?: t::class.java.name}")
    }

    private fun drain() {
        val line = pendingOutput.toString()
        pendingOutput.setLength(0)
        if (line.isBlank()) return
        if (recent.size == MAX_LOG) recent.removeFirst()
        recent.addLast(line)
        sink(line)
    }

    private companion object {
        const val MAX_LOG = 50
    }
}
