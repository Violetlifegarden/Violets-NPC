package com.huashanlunjian.glbrender.npc.script

import org.openjdk.nashorn.api.scripting.ClassFilter
import org.openjdk.nashorn.api.scripting.NashornScriptEngineFactory
import java.util.concurrent.CopyOnWriteArrayList
import javax.script.ScriptEngine

/**
 * Registry and factory for script runtime engines.
 *
 * Ships with the sandboxed Nashorn JavaScript provider (`--no-java`, `--no-syntax-extensions`, reject-all
 * [ClassFilter]). Additional runtimes can be registered via [registerProvider] without changing [GlbScriptHost].
 */
object GlbScriptEngines {
    const val JAVASCRIPT = "js"

    private val nashornFactory: NashornScriptEngineFactory? by lazy {
        runCatching { NashornScriptEngineFactory() }.getOrNull()
    }

    private val nashornProvider: ScriptEngineProvider = object : ScriptEngineProvider {
        override val languageIds: Set<String> = setOf("js", "javascript", "ecmascript")
        override val available: Boolean get() = nashornFactory != null
        override fun create(): ScriptRuntimeEngine? = createNashornEngine()?.let { wrap(it, JAVASCRIPT) }
    }

    private val customProviders = CopyOnWriteArrayList<ScriptEngineProvider>()

    val available: Boolean
        get() = nashornProvider.available

    fun registerProvider(provider: ScriptEngineProvider) {
        if (provider !in customProviders) customProviders.add(provider)
    }

    fun unregisterProvider(provider: ScriptEngineProvider) {
        customProviders.remove(provider)
    }

    /** Creates a [ScriptRuntimeEngine] for [language], checking custom providers first then built-in Nashorn. */
    fun createRuntime(language: String): ScriptRuntimeEngine? {
        val key = language.trim().lowercase()
        if (key.isEmpty()) return null
        for (provider in customProviders) {
            if (provider.available && key in provider.languageIds) return provider.create()
        }
        return if (key in nashornProvider.languageIds) nashornProvider.create() else null
    }

    /** Legacy JSR-223 entry point retained for existing callers (`ScriptSelfTest`, `SceneHarness`). */
    fun create(language: String): ScriptEngine? {
        if (language.trim().lowercase() !in nashornProvider.languageIds) return null
        return createNashornEngine()
    }

    fun wrap(engine: ScriptEngine, languageId: String = JAVASCRIPT): ScriptRuntimeEngine =
        Jsr223ScriptRuntimeEngine(languageId, engine)

    private fun createNashornEngine(): ScriptEngine? {
        val factory = nashornFactory ?: return null
        return factory.getScriptEngine(
            arrayOf("--no-java", "--no-syntax-extensions"),
            javaClass.classLoader,
            ClassFilter { false },
        )
    }
}
