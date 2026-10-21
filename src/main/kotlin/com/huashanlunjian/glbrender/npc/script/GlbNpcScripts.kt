package com.huashanlunjian.glbrender.npc.script

import com.huashanlunjian.glbrender.GlbRenderMod
import com.huashanlunjian.glbrender.npc.GlbNpc
import net.minecraft.world.entity.player.Player
import net.neoforged.fml.loading.FMLPaths
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.WeakHashMap

/**
 * Server-side script manager. Every `.js` file under `config/glbrender/scripts/` gets its own engine, evaluated once on
 * the NPC's first event, and then receives `init`/`tick`/`interact` calls for every NPC.
 *
 * Server-authoritative by construction: the client never runs scripts, so a script cannot desync a scene. A script
 * that throws is latched off by its [GlbScriptHost] (one log line) and the remaining scripts keep running.
 *
 * `/glbrender script reload` re-reads the directory; reloading also clears the per-NPC `init` marks so the fresh
 * scripts see `init` again. Not thread-safe: only the server thread touches it.
 */
object GlbNpcScripts {
    private val LOGGER = GlbRenderMod.LOGGER
    private val hosts = ArrayList<GlbScriptHost>()

    /** NPCs that already received `init`; weak so an unloaded NPC does not pin its uuid forever. */
    private val initialized = Collections.newSetFromMap(WeakHashMap<GlbNpc, Boolean>())

    private var loaded = false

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

    /** Fires `init` (once per NPC per load) and then `tick` for one server-side NPC. */
    fun tick(npc: GlbNpc) {
        ensureLoaded()
        if (hosts.isEmpty()) return
        val event = GlbScriptEvent(GlbScriptNpc(npc))
        if (initialized.add(npc)) fire("init", event)
        fire("tick", event)
    }

    fun interact(npc: GlbNpc, player: Player) {
        ensureLoaded()
        if (hosts.isEmpty()) return
        fire("interact", GlbScriptInteractEvent(GlbScriptNpc(npc), GlbScriptPlayer(player)))
    }

    private fun fire(function: String, event: GlbScriptEvent) {
        for (host in hosts) host.fire(function, event)
    }
}
