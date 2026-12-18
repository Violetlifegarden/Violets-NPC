package com.huashanlunjian.glbrender.npc

import com.huashanlunjian.glbrender.npc.data.NpcAiData
import com.huashanlunjian.glbrender.npc.data.NpcAppearanceData
import com.huashanlunjian.glbrender.npc.data.NpcClipData
import com.huashanlunjian.glbrender.npc.data.NpcCombatData
import com.huashanlunjian.glbrender.npc.data.NpcLootProfile
import com.huashanlunjian.glbrender.npc.data.NpcScriptData
import net.minecraft.nbt.CompoundTag

/**
 * Compatibility facade over [GlbNpc.data] (`NpcDataStore`).
 *
 * All synced slots, domain coercion, and NBT persistence now live in `com.huashanlunjian.glbrender.npc.data.*`
 * (with `SynchedEntityData.defineId` centralized in [GlbNpc]). This thin view preserves the existing property and
 * constant surface for the editor UI and edit packets without duplicating state or validation.
 */
class GlbNpcConfig(private val npc: GlbNpc) {

    // ---- Appearance domain ----

    var modelId: String
        get() = npc.data.appearance.modelId
        set(value) = npc.data.updateAppearance { it.copy(modelId = value) }

    var scale: Float
        get() = npc.data.appearance.scale
        set(value) = npc.data.updateAppearance { it.copy(scale = value) }

    var yawOffset: Float
        get() = npc.data.appearance.yawOffset
        set(value) = npc.data.updateAppearance { it.copy(yawOffset = value) }

    var groundOffsetY: Float
        get() = npc.data.appearance.groundOffsetY
        set(value) = npc.data.updateAppearance { it.copy(groundOffsetY = value) }

    var visible: Boolean
        get() = npc.data.appearance.visible
        set(value) = npc.data.updateAppearance { it.copy(visible = value) }

    var glowing: Boolean
        get() = npc.data.appearance.glowing
        set(value) = npc.data.updateAppearance { it.copy(glowing = value) }

    var tint: Int
        get() = npc.data.appearance.tint
        set(value) = npc.data.updateAppearance { it.copy(tint = value) }

    var materialMode: Int
        get() = npc.data.appearance.materialMode
        set(value) = npc.data.updateAppearance { it.copy(materialMode = value) }

    fun effectiveScale(descriptor: GlbModelDescriptor): Float = npc.data.appearance.effectiveScale(descriptor)
    fun effectiveYawOffset(descriptor: GlbModelDescriptor): Float = npc.data.appearance.effectiveYawOffset(descriptor)
    fun effectiveGroundOffsetY(descriptor: GlbModelDescriptor): Float =
        npc.data.appearance.effectiveGroundOffsetY(descriptor)

    // ---- AI domain ----

    var wander: Boolean
        get() = npc.data.ai.wander
        set(value) = npc.data.updateAi { it.copy(wander = value) }

    var followOwner: Boolean
        get() = npc.data.ai.followOwner
        set(value) = npc.data.updateAi { it.copy(followOwner = value) }

    var sit: Boolean
        get() = npc.data.ai.sit
        set(value) = npc.data.updateAi { it.copy(sit = value) }

    var lookPlayer: Boolean
        get() = npc.data.ai.lookPlayer
        set(value) = npc.data.updateAi { it.copy(lookPlayer = value) }

    var profession: Int
        get() = npc.data.ai.profession
        set(value) = npc.data.updateAi { it.copy(profession = value) }

    var onAttack: Int
        get() = npc.data.ai.onAttack
        set(value) = npc.data.updateAi { it.copy(onAttack = value) }

    var ai: GlbNpcAi
        get() = npc.data.ai.ai
        set(value) = npc.data.updateAi { it.copy(ai = value) }

    // ---- Combat & loot domain ----

    var maxHealth: Float
        get() = npc.data.combat.maxHealth
        set(value) = npc.data.updateCombat { it.copy(maxHealth = value) }

    var stats: GlbNpcStats
        get() = npc.data.combat.stats
        set(value) = npc.data.updateCombat { it.copy(stats = value) }

    var dropChances: String
        get() = npc.data.combat.loot.toLegacyString()
        set(value) = npc.data.updateCombat { it.copy(loot = NpcLootProfile.fromLegacyString(value)) }

    fun dropChance(index: Int): Float = npc.data.combat.loot.chance(index)

    fun setDropChance(index: Int, value: Float) {
        npc.data.updateCombat { it.copy(loot = it.loot.withChance(index, value)) }
    }

    fun effectiveMaxHealth(): Float = npc.data.combat.effectiveMaxHealth()

    // ---- Social domain ----

    var dialogs: String
        get() = npc.data.social.dialogsRaw
        set(value) = npc.data.updateSocial { it.copy(dialogsRaw = value) }

    var dialogLines: List<String>
        get() = npc.data.social.dialogLines
        set(value) = npc.data.updateSocial { it.withDialogLines(value) }

    var advanced: GlbNpcAdvanced
        get() = npc.data.social.advanced
        set(value) = npc.data.updateSocial { it.copy(advanced = value) }

    // ---- Forced clip domain ----

    var clip: String
        get() = npc.data.clip.clip
        set(value) = npc.data.updateClip { it.copy(clip = value) }

    var clipMode: Int
        get() = npc.data.clip.clipMode
        set(value) = npc.data.updateClip { it.copy(clipMode = value) }

    var clipSpeed: Float
        get() = npc.data.clip.clipSpeed
        set(value) = npc.data.updateClip { it.copy(clipSpeed = value) }

    var clipPhase: Float
        get() = npc.data.clip.clipPhase
        set(value) = npc.data.updateClip { it.copy(clipPhase = value) }

    var clipEpoch: Int
        get() = npc.data.clip.clipEpoch
        set(value) = npc.data.updateClip { it.copy(clipEpoch = value) }

    // ---- Script domain ----

    var scriptSource: String
        get() = npc.data.script.source
        set(value) = npc.data.updateScript { it.copy(source = value) }

    var scriptEnabled: Boolean
        get() = npc.data.script.enabled
        set(value) = npc.data.updateScript { it.copy(enabled = value) }

    // ---- Persistence delegates ----

    fun save(tag: CompoundTag): CompoundTag = npc.data.save(tag)
    fun load(tag: CompoundTag) = npc.data.load(tag)

    companion object {
        const val NO_TINT = NpcAppearanceData.NO_TINT
        const val DEFAULT_HEALTH = NpcCombatData.DEFAULT_HEALTH

        const val RESPONSE_RETALIATE = NpcAiData.RESPONSE_RETALIATE
        const val RESPONSE_PANIC = NpcAiData.RESPONSE_PANIC
        const val RESPONSE_FLEE = NpcAiData.RESPONSE_FLEE
        const val RESPONSE_NOTHING = NpcAiData.RESPONSE_NOTHING

        const val PROFESSION_NONE = NpcAiData.PROFESSION_NONE
        const val PROFESSION_GUARD = NpcAiData.PROFESSION_GUARD

        const val MATERIAL_PBR = NpcAppearanceData.MATERIAL_PBR
        const val MATERIAL_VANILLA = NpcAppearanceData.MATERIAL_VANILLA
        const val MATERIAL_UNLIT = NpcAppearanceData.MATERIAL_UNLIT

        const val CLIP_LOOP = NpcClipData.CLIP_LOOP
        const val CLIP_ONCE = NpcClipData.CLIP_ONCE
        const val CLIP_SPEED_MIN = NpcClipData.CLIP_SPEED_MIN
        const val CLIP_SPEED_MAX = NpcClipData.CLIP_SPEED_MAX

        const val SCALE_MIN = NpcAppearanceData.SCALE_MIN
        const val SCALE_MAX = NpcAppearanceData.SCALE_MAX

        const val DEFAULT_DROP_CHANCE = NpcLootProfile.DEFAULT_DROP_CHANCE
        const val MAX_SCRIPT_CHARS = NpcScriptData.MAX_SCRIPT_CHARS
        val DEFAULT_DROP_CHANCES: String = NpcLootProfile.DEFAULT_LEGACY_STRING

        fun normalizeDropChances(raw: String): String = NpcLootProfile.normalizeLegacyString(raw)

        fun withDropChance(raw: String, index: Int, value: Float): String =
            NpcLootProfile.withLegacyChance(raw, index, value)
    }
}
