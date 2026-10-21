package com.huashanlunjian.glbrender.npc.script

import org.openjdk.nashorn.api.scripting.ClassFilter
import org.openjdk.nashorn.api.scripting.NashornScriptEngineFactory
import javax.script.ScriptEngine

/**
 * Creates the JSR-223 engines the script host runs on. Nashorn is a bundled (JarJar) dependency because the JDK
 * removed its engine in 15; if it is missing the mod degrades to "scripts do nothing" instead of failing to load.
 *
 * Scripts get no Java interop: `--no-java` removes `Java.type`/`Packages`, and the [ClassFilter] rejects every class
 * as a second line of defence. Syntax extensions (`for each`, conditional catch) are off so a script stays portable.
 */
object GlbScriptEngines {
    const val JAVASCRIPT = "js"

    private val factory: NashornScriptEngineFactory? by lazy {
        runCatching { NashornScriptEngineFactory() }.getOrNull()
    }

    val available: Boolean
        get() = factory != null

    fun create(language: String): ScriptEngine? {
        if (language.lowercase() !in setOf("js", "javascript", "ecmascript")) return null
        val factory = factory ?: return null
        return factory.getScriptEngine(
            arrayOf("--no-java", "--no-syntax-extensions"),
            javaClass.classLoader,
            ClassFilter { false },
        )
    }
}
