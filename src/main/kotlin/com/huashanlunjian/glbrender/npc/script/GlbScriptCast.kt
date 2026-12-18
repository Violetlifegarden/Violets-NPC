package com.huashanlunjian.glbrender.npc.script

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.stage.runtime.StageCastRegistry
import com.huashanlunjian.glbrender.stage.service.StageWorld

/**
 * Script-facing global `cast` adapter backed by [StageWorld.cast].
 *
 * The underlying actor registry lives in the staging domain layer and tracks loaded NPCs via `NpcEventBus`,
 * so reloading scripts never loses already-loaded actors.
 */
class GlbScriptCast(
    private val registry: StageCastRegistry<GlbNpc> = StageWorld.cast,
) {
    internal fun register(npc: GlbNpc) {
        registry.register(npc)
    }

    fun named(name: String): GlbScriptNpc? = registry.findByName(name)?.let { GlbScriptNpc(it) }

    /** Unlike display-name lookup, never pick an arbitrary clone. */
    fun byNameId(nameId: String): GlbScriptNpc? {
        if (nameId.isBlank()) return null
        return registry.activeActors().singleOrNull { it.isAlive && it.nameId == nameId }?.let { GlbScriptNpc(it) }
    }

    fun byUuid(uuid: String): GlbScriptNpc? = registry.findByUuid(uuid)?.let { GlbScriptNpc(it) }

    fun size(): Int = registry.size()
}
