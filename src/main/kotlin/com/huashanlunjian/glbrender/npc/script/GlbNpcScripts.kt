package com.huashanlunjian.glbrender.npc.script

import com.huashanlunjian.glbrender.GlbRenderMod
import com.huashanlunjian.glbrender.npc.GlbNpc
import net.minecraft.network.chat.Component
import net.minecraft.world.damagesource.DamageSource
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
 * Events both lanes receive: `init`, `tick`, `interact`, `damaged`, `death` and `timer`. Timers are per-NPC and
 * runtime-only ([GlbScriptTimers]); every host that runs for the NPC hears the `timer` event.
 *
 * Each host also owns a [GlbScriptStage] (the script's global `stage`), a timeline clock driven exactly once per
 * server tick by [serverTick]. That is the clock a staged scene uses: a world script's `tick` fires once per NPC, so
 * several actors sharing one script would otherwise run their beats several times per tick. `stage.scene()` groups a
 * scene's beats so it can be stopped on its own.
 *
 * [cast] is bound into every engine under the same name: it resolves an actor's Display·Name or uuid to the same
 * script view an event would hand out, so a scene can drive NPCs other than the one whose event started it.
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

    /** Per-NPC script timers (`startTimer`), keyed weakly like [npcEntries]. Runtime-only, never saved. */
    private val timers = WeakHashMap<GlbNpc, GlbScriptTimers>()

    /** Actors reachable by name from every script (`cast`), filled as NPCs receive script events. */
    private val cast = GlbScriptCast()

    private var limitWarned = false
    private var loaded = false

    /** Globals every script engine receives besides `stage`. */
    private val bindings = mapOf<String, Any>("cast" to cast)

    private class NpcEntry(val source: String, val host: GlbScriptHost, val name: String) {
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
        // The timers were scheduled by the previous script instances; the fresh ones must not inherit their beats.
        timers.clear()
        // Same for actors: NPCs re-register on their next event, which is also when the fresh scripts can use them.
        cast.clear()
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
            hosts += GlbScriptHost(file.name, engine, listOf(source), bindings) { line ->
                LOGGER.info("[script {}] {}", file.name, line)
            }
        }
        if (hosts.isNotEmpty()) LOGGER.info("glbrender: {} npc script(s) loaded from {}", hosts.size, dir)
        return hosts.size
    }

    fun reload(): Int = load()

    /**
     * Drops the NPC's cached engine so the next event evaluates the newly edited source from scratch. Its timers go
     * with it: they belonged to the script version that just changed.
     */
    fun onConfigChanged(npc: GlbNpc) {
        npcEntries.remove(npc)
        timers.remove(npc)
    }

    /** Fires `init` (once per NPC per load) then `tick` for one server-side NPC, world scripts first. */
    fun tick(npc: GlbNpc) {
        ensureLoaded()
        cast.register(npc)
        val event by lazy { GlbScriptEvent(GlbScriptNpc(npc)) }
        if (hosts.isNotEmpty()) {
            val shared = event
            ensureWorldInit(npc, shared)
            hosts.forEach { it.fire("tick", shared) }
        }
        val entry = npcEntry(npc)
        if (entry != null) {
            entry.host.fire("tick", event)
            reportError(npc, entry)
        }
        fireTimers(npc)
    }

    /**
     * Advances every script's timeline clock by one tick. Called from `ServerTickEvent.Post`, exactly once per server
     * tick — unlike [tick], which runs per NPC and therefore cannot serve as a scene clock.
     */
    fun serverTick() {
        ensureLoaded()
        for (host in hosts) host.tickStage()
        for (entry in npcEntries.values.toList()) entry.host.tickStage()
    }

    fun interact(npc: GlbNpc, player: Player) {
        ensureLoaded()
        cast.register(npc)
        val event = GlbScriptInteractEvent(GlbScriptNpc(npc), GlbScriptPlayer(player))
        ensureWorldInit(npc, event)
        hosts.forEach { it.fire("interact", event) }
        val entry = npcEntry(npc) ?: return
        entry.host.fire("interact", event)
        reportError(npc, entry)
    }

    /**
     * World scripts see `init` exactly once per NPC per load, and always before their first other event. Normally the
     * first `tick` does this, but a hit can land on the very first server tick, before `tick` has run for this NPC.
     */
    private fun ensureWorldInit(npc: GlbNpc, event: GlbScriptEvent) {
        if (!initialized.add(npc)) return
        hosts.forEach { it.fire("init", event) }
    }

    /**
     * `damaged`: fired before the hit is applied, so the script still sees a live NPC. Both lanes hear it, and damage
     * is not cancellable — the event is a reaction hook, not a shield.
     */
    fun damaged(npc: GlbNpc, source: DamageSource, amount: Float) {
        ensureLoaded()
        cast.register(npc)
        val event = GlbScriptDamagedEvent(GlbScriptNpc(npc), source, amount)
        ensureWorldInit(npc, event)
        hosts.forEach { it.fire("damaged", event) }
        val entry = npcEntry(npc) ?: return
        entry.host.fire("damaged", event)
        reportError(npc, entry)
    }

    /** `death`: fired just before the vanilla death handling; the NPC's timers are dropped afterwards. */
    fun death(npc: GlbNpc, source: DamageSource) {
        ensureLoaded()
        cast.register(npc)
        val event = GlbScriptDeathEvent(GlbScriptNpc(npc), source)
        ensureWorldInit(npc, event)
        hosts.forEach { it.fire("death", event) }
        npcEntry(npc)?.let {
            it.host.fire("death", event)
            reportError(npc, it)
            // The NPC's own timeline ends with it; a scheduled callback would otherwise keep acting through a corpse.
            it.host.stage.clear()
        }
        timers.remove(npc)
    }

    /**
     * Read-only view for the editor's script console. Deliberately never creates an [NpcEntry]: opening the console on
     * a scripted NPC that has not ticked yet must not evaluate its script as a side effect. Output is capped here so a
     * full fleet of world scripts cannot make the snapshot (and its packet) arbitrarily large.
     */
    fun snapshot(npc: GlbNpc): GlbScriptConsoleSnapshot {
        val config = npc.config
        val entry = npcEntries[npc]
        val world = hosts.take(GlbScriptConsoleSnapshot.MAX_WORLD_SECTIONS).map { host ->
            GlbScriptConsoleSection(
                host.name,
                host.errored,
                host.console().takeLast(GlbScriptConsoleSnapshot.MAX_SECTION_LINES),
            )
        }
        return GlbScriptConsoleSnapshot(
            enabled = config.scriptEnabled && config.scriptSource.isNotBlank(),
            errored = entry?.host?.errored == true,
            ownName = entry?.name ?: nameOf(npc),
            ownLines = (entry?.host?.console() ?: emptyList()).takeLast(GlbScriptConsoleSnapshot.MAX_OWN_LINES),
            world = world,
        )
    }

    // ---- Script timers ----

    fun startTimer(npc: GlbNpc, id: String, ticks: Int, repeat: Boolean) {
        if (npc.level().isClientSide) return
        timers.getOrPut(npc) { GlbScriptTimers() }.start(id, ticks, repeat)
    }

    fun stopTimer(npc: GlbNpc, id: String) {
        timers[npc]?.stop(id)
    }

    fun hasTimer(npc: GlbNpc, id: String): Boolean = timers[npc]?.running(id) == true

    /** Advances this NPC's timers by one tick and fires `timer` for each id that elapsed. */
    private fun fireTimers(npc: GlbNpc) {
        val due = timers[npc]?.advance() ?: return
        if (due.isEmpty()) return
        val view = GlbScriptNpc(npc)
        for (id in due) {
            val event = GlbScriptTimerEvent(view, id)
            hosts.forEach { it.fire("timer", event) }
            npcEntries[npc]?.host?.fire("timer", event)
        }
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
        val name = nameOf(npc)
        LOGGER.info("glbrender: npc {} script active ({} chars)", name, source.length)
        val host = GlbScriptHost("npc $name", engine, listOf(source), bindings) { line ->
            LOGGER.info("[npc {}] {}", name, line)
        }
        // Fire `init` here (not in tick) so no other event can reach this script first, e.g. a hit that lands before
        // the NPC's first tick after its script was enabled.
        host.fire("init", GlbScriptEvent(GlbScriptNpc(npc)))
        return NpcEntry(source, host, name).also { npcEntries[npc] = it }
    }

    // displayName never falls back to null (it resolves to the type's translation key), so use the custom name and
    // otherwise the uuid: every unnamed NPC would otherwise log under the same "entity.glbrender.glb_npc" tag.
    private fun nameOf(npc: GlbNpc): String =
        npc.customName?.string?.takeIf { it.isNotBlank() } ?: npc.uuid.toString().take(8)

    /** Each live Nashorn engine costs a few MB; cap the per-NPC fleet so a wall of scripted NPCs cannot exhaust the heap. */
    private const val MAX_NPC_SCRIPTS = 64

    /** Players within this many blocks hear that a script of theirs stopped (same chat path as `say`). */
    private const val ERROR_RANGE_SQR = 16.0 * 16.0
}
