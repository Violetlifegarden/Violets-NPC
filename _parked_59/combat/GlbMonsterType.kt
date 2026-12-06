package com.huashanlunjian.glbrender.npc.combat

import com.mojang.serialization.Codec
import net.minecraft.util.StringRepresentable
import java.util.Locale

/**
 * How a given entity type relates to the NPC, ported from TouhouLittleMaid's MIT `MonsterType` enum and adapted
 * for the GLB NPC. Three buckets drive the attack predicate: FRIENDLY is never attacked, HOSTILE is always attacked,
 * NEUTRAL is attacked only in retaliation (see [GlbDefaultMonsterType.canAttack]).
 *
 * [CODEC]/serialised name match TLM so the whitelist round-trips through NBT the same way.
 */
enum class GlbMonsterType : StringRepresentable {
    FRIENDLY,
    NEUTRAL,
    HOSTILE;

    override fun getSerializedName(): String = name.lowercase(Locale.ROOT)

    companion object {
        val CODEC: Codec<GlbMonsterType> = StringRepresentable.fromEnum { entries.toTypedArray() }

        /** Cycle to the next bucket (used by a future editor control). Ordinals wrap like TLM's getNext(). */
        fun next(current: GlbMonsterType): GlbMonsterType =
            entries[(current.ordinal + 1) % entries.size]
    }
}
