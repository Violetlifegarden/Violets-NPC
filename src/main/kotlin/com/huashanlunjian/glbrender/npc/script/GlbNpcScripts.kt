package com.huashanlunjian.glbrender.npc.script

import com.huashanlunjian.glbrender.GlbRenderMod
import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.data.NpcDataDomain
import com.huashanlunjian.glbrender.npc.event.NpcEventListener
import com.huashanlunjian.glbrender.stage.service.StageWorld
import net.minecraft.network.chat.Component
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.player.Player
import net.neoforged.fml.loading.FMLPaths
import java.nio.file.Path
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Server-side script lifecycle manager (world scripts under `config/glbrender/scripts/` + per-NPC scripts).
 *
 * Delegates actor registry ([StageWorld.cast]) and per-NPC timers to the staging domain layer so reloading scripts
 * never drops live world actors and non-script subsystems share the same domain state. Additional global script
 * services can be registered via [registerGlobalBinding] without modifying this manager.
 */
object GlbNpcScripts {
    private val LOGGER = GlbRenderMod.LOGGER
    private val hosts = ArrayList<GlbScriptHost>()

    /** Last initialized world selector per actor. Changing the selector must initialize the new host. */
    private val initialized = WeakHashMap<GlbNpc, String>()

    /** One evaluated script host per NPC carrying an enabled script, keyed weakly by the entity. */
    private val npcEntries = WeakHashMap<GlbNpc, NpcEntry>()

    /** Script-facing adapter over [StageWorld.cast], bound into every script engine as `cast`. */
    private val cast = GlbScriptCast(StageWorld.cast)

    /** Extensible global bindings registered by external subsystems (bound alongside `stage` and `cast`). */
    private val extraBindingProviders = ConcurrentHashMap<String, () -> Any>()

    private var limitWarned = false
    private var loaded = false

    /** Listener registered on [com.huashanlunjian.glbrender.npc.event.NpcEventBus] during mod bootstrap. */
    val listener: NpcEventListener = object : NpcEventListener {
        override fun onServerTick(npc: GlbNpc) = tick(npc)
        override fun onCue(npc: GlbNpc, id: String) {
            ensureLoaded()
            val event = GlbScriptCueEvent(GlbScriptNpc(npc), id)
            fireWorld(npc, "cue", event)
            npcEntry(npc)?.let { entry ->
                entry.host.fire("cue", event)
                reportError(npc, entry)
            }
        }
        override fun onInteract(npc: GlbNpc, player: Player) = interact(npc, player)
        override fun onDamaged(npc: GlbNpc, source: DamageSource, amount: Float) = damaged(npc, source, amount)
        override fun onDeath(npc: GlbNpc, source: DamageSource) = death(npc, source)
        override fun onConfigChanged(npc: GlbNpc, domain: NpcDataDomain) {
            if (domain == NpcDataDomain.SCRIPT) onConfigChanged(npc)
        }
    }

    private class NpcEntry(val source: String, val host: GlbScriptHost, val name: String) {
        var errorReported = false
    }

    /**
     * Registers an additional global object injected into every newly evaluated script host.
     * Reserved names (`stage`, `cast`) and blank names are rejected.
     */
    fun registerGlobalBinding(name: String, provider: () -> Any): Boolean {
        val key = name.trim()
        if (key.isEmpty() || key == "stage" || key == "cast") return false
        extraBindingProviders[key] = provider
        return true
    }

    fun unregisterGlobalBinding(name: String) {
        extraBindingProviders.remove(name.trim())
    }

    internal fun resolveGlobalBindings(): Map<String, Any> {
        val result = LinkedHashMap<String, Any>(1 + extraBindingProviders.size)
        result["cast"] = cast
        for ((key, provider) in extraBindingProviders) {
            result[key] = provider()
        }
        return result
    }

    fun directory() = FMLPaths.CONFIGDIR.get().resolve("glbrender").resolve("scripts").toFile()

    fun ensureLoaded() {
        if (!loaded) load()
    }

    fun load(): Int {
        loaded = true
        hosts.forEach { it.close() }
        hosts.clear()
        initialized.clear()
        // Timers belonged to the previous script instances; drop them while preserving StageWorld.cast.
        StageWorld.clearAllTimers()
        val dir = directory()
        if (!dir.isDirectory && !dir.mkdirs()) {
            LOGGER.warn("glbrender: could not create script directory {}", dir)
            return 0
        }
        hosts += loadWorldScripts(dir.toPath())
        if (hosts.isNotEmpty()) LOGGER.info("glbrender: {} npc script(s) loaded from {}", hosts.size, dir)
        return hosts.size
    }

    internal fun loadWorldScripts(directory: Path): List<GlbScriptHost> {
        val files = directory.toFile().listFiles { file ->
            (file.isFile && file.name.endsWith(".js", ignoreCase = true)) || PerformanceScripts.isPackage(file.toPath())
        } ?: return emptyList()
        return files.sortedBy { it.name }.mapNotNull { file ->
            try {
                val runtime = checkNotNull(GlbScriptEngines.createRuntime(GlbScriptEngines.JAVASCRIPT)) {
                    "JavaScript engine unavailable"
                }
                val log: (String) -> Unit = { line -> LOGGER.info("[script {}] {}", file.name, line) }
                if (file.isDirectory) {
                    val show = PerformanceScripts.read(file.toPath())
                    GlbScriptHost(file.name, runtime, show.program, resolveGlobalBindings(), log).takeIf { it.load() }
                } else {
                    GlbScriptHost(file.name, runtime, listOf(file.readText()), resolveGlobalBindings(), log)
                }
            } catch (failure: Exception) {
                LOGGER.warn("glbrender: cannot load script {}: {}", file.name, failure.message)
                null
            }
        }
    }

    fun reload(): Int = load()

    fun hasWorldScript(id: String): Boolean = hosts.any { it.name == id }

    /** Looking at assignments must not restart a healthy script or clear its pending timers. */
    fun retryIfFailed(npc: GlbNpc) {
        if (npcEntries[npc]?.host?.errored == true) onConfigChanged(npc)
    }

    /** Drops the NPC's cached script host and its script timers so the edited source evaluates cleanly. */
    fun onConfigChanged(npc: GlbNpc) {
        npcEntries.remove(npc)
        StageWorld.clearTimers(npc)
    }

    fun tick(npc: GlbNpc) {
        ensureLoaded()
        cast.register(npc)
        val event by lazy { GlbScriptEvent(GlbScriptNpc(npc)) }
        if (hosts.isNotEmpty()) fireWorld(npc, "tick", event)
        val entry = npcEntry(npc)
        if (entry != null) {
            entry.host.fire("tick", event)
            reportError(npc, entry)
        }
        fireTimers(npc)
    }

    fun serverTick() {
        ensureLoaded()
        for (host in hosts) host.tickStage()
        for (entry in npcEntries.values.toList()) entry.host.tickStage()
    }

    fun interact(npc: GlbNpc, player: Player) {
        ensureLoaded()
        cast.register(npc)
        val event = GlbScriptInteractEvent(GlbScriptNpc(npc), GlbScriptPlayer(player))
        fireWorld(npc, "interact", event)
        val entry = npcEntry(npc) ?: return
        entry.host.fire("interact", event)
        reportError(npc, entry)
    }

    /** Route only this actor's event. World timelines and other actors still share the same host. */
    private fun fireWorld(npc: GlbNpc, function: String, event: GlbScriptEvent) {
        val script = npc.data.script
        if (initialized[npc] != script.worldScriptId) {
            initialized[npc] = script.worldScriptId
            for (host in hosts) if (script.acceptsWorldScript(host.name)) host.fire("init", event)
        }
        for (host in hosts) if (script.acceptsWorldScript(host.name)) host.fire(function, event)
    }

    fun damaged(npc: GlbNpc, source: DamageSource, amount: Float) {
        ensureLoaded()
        cast.register(npc)
        val event = GlbScriptDamagedEvent(GlbScriptNpc(npc), source, amount)
        fireWorld(npc, "damaged", event)
        val entry = npcEntry(npc) ?: return
        entry.host.fire("damaged", event)
        reportError(npc, entry)
    }

    fun death(npc: GlbNpc, source: DamageSource) {
        ensureLoaded()
        cast.register(npc)
        val event = GlbScriptDeathEvent(GlbScriptNpc(npc), source)
        fireWorld(npc, "death", event)
        npcEntry(npc)?.let {
            it.host.fire("death", event)
            reportError(npc, it)
            it.host.stage.clear()
        }
        StageWorld.clearTimers(npc)
    }

    fun snapshot(npc: GlbNpc): GlbScriptConsoleSnapshot {
        val scriptData = npc.data.script
        val entry = npcEntries[npc]
        val world = hosts.filter { scriptData.acceptsWorldScript(it.name) }
            .take(GlbScriptConsoleSnapshot.MAX_WORLD_SECTIONS)
            .map { host ->
                GlbScriptConsoleSection(
                    host.name,
                    host.errored,
                    host.console().takeLast(GlbScriptConsoleSnapshot.MAX_SECTION_LINES),
                )
            }
        return GlbScriptConsoleSnapshot(
            enabled = scriptData.enabled && scriptData.source.isNotBlank(),
            errored = entry?.host?.errored == true,
            ownName = entry?.name ?: nameOf(npc),
            ownLines = (entry?.host?.console() ?: emptyList()).takeLast(GlbScriptConsoleSnapshot.MAX_OWN_LINES),
            world = world,
        )
    }

    // ---- Timer compatibility delegates (forwarded to StageWorld) ----

    fun startTimer(npc: GlbNpc, id: String, ticks: Int, repeat: Boolean) {
        StageWorld.startTimer(npc, id, ticks, repeat)
    }

    fun stopTimer(npc: GlbNpc, id: String) {
        StageWorld.stopTimer(npc, id)
    }

    fun hasTimer(npc: GlbNpc, id: String): Boolean = StageWorld.hasTimer(npc, id)

    private fun fireTimers(npc: GlbNpc) {
        val due = StageWorld.advanceTimers(npc)
        if (due.isEmpty()) return
        val view = GlbScriptNpc(npc)
        for (id in due) {
            val event = GlbScriptTimerEvent(view, id)
            fireWorld(npc, "timer", event)
            npcEntries[npc]?.host?.fire("timer", event)
        }
    }

    private fun reportError(npc: GlbNpc, entry: NpcEntry) {
        if (!entry.host.errored || entry.errorReported) return
        entry.errorReported = true
        val message = Component.literal("[script] " + entry.name + " stopped after an error; see the server log.")
        for (player in npc.level().players()) {
            if (player.distanceToSqr(npc) <= ERROR_RANGE_SQR) player.displayClientMessage(message, false)
        }
    }

    private fun npcEntry(npc: GlbNpc): NpcEntry? {
        val scriptData = npc.data.script
        if (!scriptData.enabled || scriptData.source.isBlank()) {
            npcEntries.remove(npc)
            return null
        }
        val source = scriptData.source
        npcEntries[npc]?.let { if (it.source == source) return it }
        if (npcEntries.size >= MAX_NPC_SCRIPTS && npc !in npcEntries) {
            if (!limitWarned) {
                limitWarned = true
                LOGGER.warn("glbrender: more than {} NPC scripts active, further NPC scripts are skipped", MAX_NPC_SCRIPTS)
            }
            return null
        }
        val runtime = GlbScriptEngines.createRuntime(GlbScriptEngines.JAVASCRIPT) ?: return null
        val name = nameOf(npc)
        LOGGER.info("glbrender: npc {} script active ({} chars)", name, source.length)
        val host = GlbScriptHost("npc $name", runtime, listOf(source), resolveGlobalBindings()) { line ->
            LOGGER.info("[npc {}] {}", name, line)
        }
        host.fire("init", GlbScriptEvent(GlbScriptNpc(npc)))
        return NpcEntry(source, host, name).also { npcEntries[npc] = it }
    }

    private fun nameOf(npc: GlbNpc): String =
        npc.nameId.ifEmpty { npc.customName?.string?.takeIf { it.isNotBlank() } ?: npc.uuid.toString().take(8) }

    private const val MAX_NPC_SCRIPTS = 64
    private const val ERROR_RANGE_SQR = 16.0 * 16.0
}
