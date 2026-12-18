package com.huashanlunjian.glbrender.npc.data

import com.huashanlunjian.glbrender.npc.GlbNpcAi
import net.minecraft.nbt.CompoundTag

/**
 * Unified AI configuration domain combining the top-level behavioral switches (`wander`, `followOwner`, `sit`,
 * `lookPlayer`, `profession`, `onAttack`) with the navigation/environment block ([GlbNpcAi]).
 */
data class NpcAiData(
    val wander: Boolean = true,
    val followOwner: Boolean = false,
    val sit: Boolean = false,
    val lookPlayer: Boolean = true,
    val profession: Int = PROFESSION_NONE,
    val onAttack: Int = RESPONSE_NOTHING,
    val ai: GlbNpcAi = GlbNpcAi(),
) {
    fun coerced(): NpcAiData = NpcAiData(
        wander = wander,
        followOwner = followOwner,
        sit = sit,
        lookPlayer = lookPlayer,
        profession = profession.coerceIn(PROFESSION_NONE, PROFESSION_GUARD),
        onAttack = onAttack.coerceIn(RESPONSE_RETALIATE, RESPONSE_NOTHING),
        ai = ai.coerced(),
    )

    fun toTag(): CompoundTag = CompoundTag().also { tag ->
        tag.putBoolean(KEY_WANDER, wander)
        tag.putBoolean(KEY_FOLLOW_OWNER, followOwner)
        tag.putBoolean(KEY_SIT, sit)
        tag.putBoolean(KEY_LOOK_PLAYER, lookPlayer)
        tag.putInt(KEY_PROFESSION, profession)
        tag.putInt(KEY_ON_ATTACK, onAttack)
        tag.put(KEY_AI, ai.toTag())
    }

    companion object {
        const val RESPONSE_RETALIATE = 0
        const val RESPONSE_PANIC = 1
        const val RESPONSE_FLEE = 2
        const val RESPONSE_NOTHING = 3

        const val PROFESSION_NONE = 0
        const val PROFESSION_GUARD = 1

        private const val KEY_WANDER = "Wander"
        private const val KEY_FOLLOW_OWNER = "FollowOwner"
        private const val KEY_SIT = "Sit"
        private const val KEY_LOOK_PLAYER = "LookPlayer"
        private const val KEY_PROFESSION = "Profession"
        private const val KEY_ON_ATTACK = "OnAttack"
        private const val KEY_AI = "Ai"

        // Legacy entity-root NBT keys (v1 saves).
        private const val LEGACY_WANDER = "GlbWander"
        private const val LEGACY_FOLLOW_OWNER = "GlbFollowOwner"
        private const val LEGACY_SIT = "GlbSit"
        private const val LEGACY_LOOK_PLAYER = "GlbLookPlayer"
        private const val LEGACY_PROFESSION = "GlbProfession"
        private const val LEGACY_ON_ATTACK = "GlbOnAttack"
        private const val LEGACY_AI = "GlbAi"

        fun fromTag(tag: CompoundTag): NpcAiData = NpcAiData(
            wander = if (tag.contains(KEY_WANDER)) tag.getBoolean(KEY_WANDER) else true,
            followOwner = if (tag.contains(KEY_FOLLOW_OWNER)) tag.getBoolean(KEY_FOLLOW_OWNER) else false,
            sit = if (tag.contains(KEY_SIT)) tag.getBoolean(KEY_SIT) else false,
            lookPlayer = if (tag.contains(KEY_LOOK_PLAYER)) tag.getBoolean(KEY_LOOK_PLAYER) else true,
            profession = if (tag.contains(KEY_PROFESSION)) tag.getInt(KEY_PROFESSION) else PROFESSION_NONE,
            onAttack = if (tag.contains(KEY_ON_ATTACK)) tag.getInt(KEY_ON_ATTACK) else RESPONSE_NOTHING,
            ai = if (tag.contains(KEY_AI)) GlbNpcAi.fromTag(tag.getCompound(KEY_AI)) else GlbNpcAi(),
        )

        fun fromLegacyEntityTag(tag: CompoundTag): NpcAiData = NpcAiData(
            wander = if (tag.contains(LEGACY_WANDER)) tag.getBoolean(LEGACY_WANDER) else true,
            followOwner = if (tag.contains(LEGACY_FOLLOW_OWNER)) tag.getBoolean(LEGACY_FOLLOW_OWNER) else false,
            sit = if (tag.contains(LEGACY_SIT)) tag.getBoolean(LEGACY_SIT) else false,
            lookPlayer = if (tag.contains(LEGACY_LOOK_PLAYER)) tag.getBoolean(LEGACY_LOOK_PLAYER) else true,
            profession = if (tag.contains(LEGACY_PROFESSION)) tag.getInt(LEGACY_PROFESSION) else PROFESSION_NONE,
            onAttack = if (tag.contains(LEGACY_ON_ATTACK)) tag.getInt(LEGACY_ON_ATTACK) else RESPONSE_NOTHING,
            ai = if (tag.contains(LEGACY_AI)) GlbNpcAi.fromTag(tag.getCompound(LEGACY_AI)) else GlbNpcAi(),
        ).coerced()
    }
}
