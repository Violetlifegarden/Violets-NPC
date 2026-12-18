package com.huashanlunjian.glbrender.npc.script

import java.io.PrintWriter
import java.io.Writer
import javax.script.Invocable
import javax.script.ScriptContext
import javax.script.ScriptEngine

/**
 * Pluggable script runtime abstraction used by [GlbScriptHost].
 *
 * Isolates host lifecycle, console capture, and event dispatch from JSR-223 / Nashorn specifics so alternate
 * runtimes or DSL evaluators can be registered without modifying [GlbScriptHost] or the staging domain layer.
 */
interface ScriptRuntimeEngine {
    val languageId: String

    fun bind(name: String, value: Any)

    fun setWriters(output: Writer, error: Writer)

    fun eval(source: String)

    fun evalNamed(filename: String, source: String) = eval(source)

    fun invokeFunction(name: String, vararg args: Any?): Any?

    fun isMissingFunction(error: Throwable): Boolean =
        generateSequence(error) { it.cause }.any { it is NoSuchMethodException }
}

/** Factory/registration contract for a script language backend. */
interface ScriptEngineProvider {
    val languageIds: Set<String>
    val available: Boolean
    fun create(): ScriptRuntimeEngine?
}

/** Standard JSR-223 adapter backing Nashorn (and any other `javax.script` engine). */
class Jsr223ScriptRuntimeEngine(
    override val languageId: String,
    private val engine: ScriptEngine,
) : ScriptRuntimeEngine {
    override fun bind(name: String, value: Any) {
        engine.put(name, value)
    }

    override fun setWriters(output: Writer, error: Writer) {
        engine.context.writer = PrintWriter(output, true)
        engine.context.errorWriter = PrintWriter(error, true)
    }

    override fun eval(source: String) {
        engine.eval(source)
    }

    override fun evalNamed(filename: String, source: String) {
        val scope = engine.getBindings(ScriptContext.ENGINE_SCOPE)
        val previous = scope.put(ScriptEngine.FILENAME, filename)
        try {
            engine.eval(source)
        } finally {
            if (previous == null) scope.remove(ScriptEngine.FILENAME) else scope[ScriptEngine.FILENAME] = previous
        }
    }

    override fun invokeFunction(name: String, vararg args: Any?): Any? =
        (engine as Invocable).invokeFunction(name, *args)
}
