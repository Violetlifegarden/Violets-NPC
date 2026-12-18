package com.huashanlunjian.glbrender.npc.data

import com.huashanlunjian.glbrender.npc.GlbNpcInventory
import com.huashanlunjian.glbrender.npc.GlbNpcStats
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.FloatTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.Tag
import java.util.Locale

/**
 * Strongly typed per-loot-slot drop probabilities (`0..100` each, fixed [GlbNpcInventory.LOOT_SLOTS] entries).
 * Replaces the legacy `|`-delimited string representation while retaining format/parse helpers for editor and v1 saves.
 */
data class NpcLootProfile(
    val chances: List<Float> = DEFAULT_CHANCES,
) {
    fun chance(index: Int): Float = chances.getOrElse(index) { DEFAULT_DROP_CHANCE }

    fun withChance(index: Int, value: Float): NpcLootProfile {
        val next = chances.toMutableList()
        while (next.size < GlbNpcInventory.LOOT_SLOTS) next += DEFAULT_DROP_CHANCE
        if (index in 0 until GlbNpcInventory.LOOT_SLOTS) {
            next[index] = normalizeChance(value)
        }
        return NpcLootProfile(next.take(GlbNpcInventory.LOOT_SLOTS))
    }

    fun coerced(): NpcLootProfile = NpcLootProfile(
        List(GlbNpcInventory.LOOT_SLOTS) { index ->
            normalizeChance(chances.getOrElse(index) { DEFAULT_DROP_CHANCE })
        },
    )

    /** Canonical `|`-separated string (one decimal per slot) used by the legacy editor context. */
    fun toLegacyString(): String =
        coerced().chances.joinToString("|") { formatChance(it) }

    fun toTag(): ListTag = ListTag().also { list ->
        for (value in coerced().chances) {
            list.add(FloatTag.valueOf(value))
        }
    }

    companion object {
        const val DEFAULT_DROP_CHANCE = 100.0f

        val DEFAULT_CHANCES: List<Float> = List(GlbNpcInventory.LOOT_SLOTS) { DEFAULT_DROP_CHANCE }

        val DEFAULT_LEGACY_STRING: String =
            DEFAULT_CHANCES.joinToString("|") { formatChance(it) }

        fun normalizeChance(value: Float): Float =
            if (!value.isFinite()) DEFAULT_DROP_CHANCE else value.coerceIn(0.0f, 100.0f)

        fun formatChance(value: Float): String = "%.1f".format(Locale.ROOT, normalizeChance(value))

        fun fromLegacyString(raw: String): NpcLootProfile {
            val parts = raw.split('|')
            return NpcLootProfile(
                List(GlbNpcInventory.LOOT_SLOTS) { index ->
                    normalizeChance(parts.getOrNull(index)?.trim()?.toFloatOrNull() ?: DEFAULT_DROP_CHANCE)
                },
            )
        }

        fun normalizeLegacyString(raw: String): String = fromLegacyString(raw).toLegacyString()

        fun withLegacyChance(raw: String, index: Int, value: Float): String =
            fromLegacyString(raw).withChance(index, value).toLegacyString()

        fun fromTag(list: ListTag): NpcLootProfile = NpcLootProfile(
            List(GlbNpcInventory.LOOT_SLOTS) { index ->
                if (index < list.size) normalizeChance(list.getFloat(index)) else DEFAULT_DROP_CHANCE
            },
        )
    }
}

/**
 * Combat, survivability, respawn cycle, and loot drop configuration owned by `NpcCombatComponent` &
 * `NpcLifecycleComponent`.
 */
data class NpcCombatData(
    val maxHealth: Float = Float.NaN,
    val stats: GlbNpcStats = GlbNpcStats(),
    val loot: NpcLootProfile = NpcLootProfile(),
) {
    fun effectiveMaxHealth(): Float = maxHealth.takeUnless { it.isNaN() } ?: DEFAULT_HEALTH

    fun coerced(): NpcCombatData = NpcCombatData(
        maxHealth = if (maxHealth.isFinite()) maxHealth.coerceIn(MIN_HEALTH, MAX_HEALTH) else Float.NaN,
        stats = stats.coerced(),
        loot = loot.coerced(),
    )

    fun toTag(): CompoundTag = CompoundTag().also { tag ->
        if (!maxHealth.isNaN()) tag.putFloat(KEY_MAX_HEALTH, maxHealth)
        tag.put(KEY_STATS, stats.toTag())
        tag.put(KEY_LOOT, loot.toTag())
    }

    companion object {
        const val DEFAULT_HEALTH = 20.0f
        const val MIN_HEALTH = 1.0f
        const val MAX_HEALTH = 512.0f

        private const val KEY_MAX_HEALTH = "MaxHealth"
        private const val KEY_STATS = "Stats"
        private const val KEY_LOOT = "LootChances"

        // Legacy entity-root NBT keys (v1 saves).
        private const val LEGACY_MAX_HEALTH = "GlbMaxHealth"
        private const val LEGACY_STATS = "GlbStats"
        private const val LEGACY_DROP_CHANCES = "GlbDropChances"

        fun fromTag(tag: CompoundTag): NpcCombatData = NpcCombatData(
            maxHealth = if (tag.contains(KEY_MAX_HEALTH)) tag.getFloat(KEY_MAX_HEALTH) else Float.NaN,
            stats = if (tag.contains(KEY_STATS)) GlbNpcStats.fromTag(tag.getCompound(KEY_STATS)) else GlbNpcStats(),
            loot = if (tag.contains(KEY_LOOT)) {
                NpcLootProfile.fromTag(tag.getList(KEY_LOOT, Tag.TAG_FLOAT.toInt()))
            } else {
                NpcLootProfile()
            },
        )

        fun fromLegacyEntityTag(tag: CompoundTag): NpcCombatData = NpcCombatData(
            maxHealth = if (tag.contains(LEGACY_MAX_HEALTH)) tag.getFloat(LEGACY_MAX_HEALTH) else Float.NaN,
            stats = if (tag.contains(LEGACY_STATS)) {
                GlbNpcStats.fromTag(tag.getCompound(LEGACY_STATS))
            } else {
                GlbNpcStats()
            },
            loot = if (tag.contains(LEGACY_DROP_CHANCES)) {
                NpcLootProfile.fromLegacyString(tag.getString(LEGACY_DROP_CHANCES))
            } else {
                NpcLootProfile()
            },
        ).coerced()
    }
}
