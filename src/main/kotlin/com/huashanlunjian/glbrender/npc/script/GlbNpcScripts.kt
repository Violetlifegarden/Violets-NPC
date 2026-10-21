package com.huashanlunjian.glbrender.npc.script

import com.huashanlunjian.glbrender.GlbRenderMod
import com.huashanlunjian.glbrender.npc.GlbNpc
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.player.Player
import net.neoforged.fml.loading.FMLPaths
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.WeakHashMap

/**
 * Server-side script manager. Two kinds of scripts feed the same event surface:
 *
 * - **World scripts**: every `.js` file under `config/glbrender/scripts/` gets its own engine and runs for *every* NPC
 *   (scenery/demo logic).
 * - **NPC scripts**: an NPC's own [com.huashanlunjian.glbrender.npc.GlbNpcConfig.scriptSource], enabled per instance
 *   and edited on the Advanced·Script page. Each scripted NPC gets its own engine, rebuilt whenever the source text
 *   changes, so editing a script never leaks state from the previous version.
 *
 * Server-authoritative by construction: the client never runs scripts, so a script cannot desync a scene. A script
 * that throws is latched off by its [GlbScriptHost] (one log line) and the remaining scripts keep running.
 *
 * `/glbrender script reload` re-reads the directory; reloading also clears the per-NPC `init` marks so the fresh
 * world scripts see `init` again. Not thread-safe: only the server thread touches it.
 */
object GlbNpcScripts {
    private val LOGGER = GlbRenderMod.LOGGER
    private val hosts = ArrayList<GlbScriptHost>()

    /** NPCs that already received `init` from the world scripts; weak so an unloaded NPC does not pin its uuid. */
    private val initialized = Collections.newSetFromMap(WeakHashMap<GlbNpc, Boolean>())

    /** One evaluated engine per NPC that carries its own enabled script, keyed weakly by the entity. */
    private val npcEntries = WeakHashMap<GlbNpc, NpcEntry>()

    private var limitWarned = false
    private var loaded = false

    private class NpcEntry(val source: String, val host: GlbScriptHost, val name: String) {
        var initialized = false
        var errorReported = false
    }

    fun directory() = FMLPaths.CONFIGDIR.get().resolve("glbrender").resolve("scripts").toFile()

    /** Loads the scripts once (normally from the server-started event); a no-op afterwards until [reload]. */
    fun ensureLoaded() {
        if (!loaded) load()
    }

    fun load(): Int {
        loaded = true
        hosts.clear()
        initialized.clear()
        val dir = directory()
        if (!dir.isDirectory && !dir.mkdirs()) {
            LOGGER.warn("glbrender: could not create script directory {}", dir)
            return 0
        }
        val files = dir.listFiles { file -> file.isFile && file.name.endsWith(".js", ignoreCase = true) }
            ?.sortedBy { it.name }
            ?: return 0
        for (file in files) {
            val engine = GlbScriptEngines.create(GlbScriptEngines.JAVASCRIPT)
            if (engine == null) {
                // No engine means every file would fail the same way; log once and leave the rest unloaded.
                LOGGER.error("glbrender: JavaScript engine unavailable, npc scripts disabled")
                break
            }
            val source = try {
                file.readText(StandardCharsets.UTF_8)
            } catch (t: Throwable) {
                LOGGER.warn("glbrender: could not read script {}: {}", file.name, t.message)
                continue
            }
            hosts += GlbScriptHost(file.name, engine, listOf(source)) { line ->
                LOGGER.info("[script {}] {}", file.name, line)
            }
        }
        if (hosts.isNotEmpty()) LOGGER.info("glbrender: {} npc script(s) loaded from {}", hosts.size, dir)
        return hosts.size
    }

    fun reload(): Int = load()

    /** Drops the NPC's cached engine so the next event evaluates the newly edited source from scratch. */
    fun onConfigChanged(npc: GlbNpc) {
        npcEntries.remove(npc)
    }

    /** Fires `init` (once per NPC per load) then `tick` for one server-side NPC, world scripts first. */
    fun tick(npc: GlbNpc) {
        ensureLoaded()
        val event by lazy { GlbScriptEvent(GlbScriptNpc(npc)) }
        if (hosts.isNotEmpty()) {
            val shared = event
            if (initialized.add(npc)) hosts.forEach { it.fire("init", shared) }
            hosts.forEach { it.fire("tick", shared) }
        }
        val entry = npcEntry(npc) ?: return
        val own = event
        if (!entry.initialized) {
            entry.initialized = true
            entry.host.fire("init", own)
        }
        entry.host.fire("tick", own)
        reportError(npc, entry)
    }

    fun interact(npc: GlbNpc, player: Player) {
        ensureLoaded()
        val event = GlbScriptInteractEvent(GlbScriptNpc(npc), GlbScriptPlayer(player))
        hosts.forEach { it.fire("interact", event) }
        val entry = npcEntry(npc) ?: return
        entry.host.fire("interact", event)
        reportError(npc, entry)
    }

    /**
     * A thrown script latches the host off for good (the error is in the log), which from inside the game looks like
     * "my script stopped working" with no explanation. Tell nearby players once, per activation, where to look.
     */
    private fun reportError(npc: GlbNpc, entry: NpcEntry) {
        if (!entry.host.errored || entry.errorReported) return
        entry.errorReported = true
        val message = Component.literal("[script] " + entry.name + " stopped after an error; see the server log.")
        for (player in npc.level().players()) {
            if (player.distanceToSqr(npc) <= ERROR_RANGE_SQR) player.displayClientMessage(message, false)
        }
    }

    /**
     * The NPC's live per-NPC host, or null when it has no enabled script. Rebuilds (with a fresh engine) whenever the
     * source text differs from the evaluated one, so `init` runs again against the new script.
     */
    private fun npcEntry(npc: GlbNpc): NpcEntry? {
        val config = npc.config
        if (!config.scriptEnabled || config.scriptSource.isBlank()) {
            npcEntries.remove(npc)
            return null
        }
        val source = config.scriptSource
        npcEntries[npc]?.let { if (it.source == source) return it }
        if (npcEntries.size >= MAX_NPC_SCRIPTS && npc !in npcEntries) {
            if (!limitWarned) {
                limitWarned = true
                LOGGER.warn("glbrender: more than {} NPC scripts active, further NPC scripts are skipped", MAX_NPC_SCRIPTS)
            }
            return null
        }
        val engine = GlbScriptEngines.create(GlbScriptEngines.JAVASCRIPT) ?: return null
        // displayName never falls back to null (it resolves to the type's translation key), so use the custom name and
        // otherwise the uuid: every unnamed NPC would otherwise log under the same "entity.glbrender.glb_npc" tag.
        val name = npc.customName?.string?.takeIf { it.isNotBlank() } ?: npc.uuid.toString().take(8)
        LOGGER.info("glbrender: npc {} script active ({} chars)", name, source.length)
        val host = GlbScriptHost("npc $name", engine, listOf(source)) { line -> LOGGER.info("[npc {}] {}", name, line) }
        return NpcEntry(source, host, name).also { npcEntries[npc] = it }
    }

    /** Each live Nashorn engine costs a few MB; cap the per-NPC fleet so a wall of scripted NPCs cannot exhaust the heap. */
    private const val MAX_NPC_SCRIPTS = 64

    /** Players within this many blocks hear that a script of theirs stopped (same chat path as `say`). */
    private const val ERROR_RANGE_SQR = 16.0 * 16.0
}
