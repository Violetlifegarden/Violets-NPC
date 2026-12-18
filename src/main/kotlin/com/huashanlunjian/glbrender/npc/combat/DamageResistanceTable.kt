package com.huashanlunjian.glbrender.npc.combat

import kotlin.math.max

/**
 * Pure-JVM 47-type Minecraft 1.21.1 vanilla `DamageType` resistance table with bidirectional coarse-group
 * fallback (`melee` / `arrow` / `explosion`) and per-type percentage overrides (`[-1000%, +1000%]`).
 *
 * Includes MC 1.21.1's 3 additions over 1.20.1: `wind_charge`, `campfire`, and `spit`.
 * Formula:
 * - Per-type percentage `pct`: `multiplier = max(0, 1 - pct / 100)` (`+100%` = immune, `0%` = normal, `-100%` = 2x).
 * - Legacy coarse group `r` (`[0, 2]`): `multiplier = max(0, 2 - r)` (`r = 2` -> `0x`, `r = 1` -> `1x`, `r = 0` -> `2x`).
 */
object DamageResistanceTable {
    const val MIN_PERCENT = -1000.0f
    const val MAX_PERCENT = 1000.0f

    const val GROUP_NONE = -1
    const val GROUP_MELEE = 0
    const val GROUP_ARROW = 1
    const val GROUP_EXPLOSION = 2

    /** All 47 vanilla MC 1.21.1 `minecraft:<path>` damage type paths. */
    val VANILLA_1_21_1_TYPES: List<String> = listOf(
        "in_fire",
        "lightning_bolt",
        "on_fire",
        "lava",
        "hot_floor",
        "in_wall",
        "cramming",
        "drown",
        "starve",
        "cactus",
        "fall",
        "fly_into_wall",
        "out_of_world",
        "generic",
        "magic",
        "wither",
        "dragon_breath",
        "dry_out",
        "sweet_berry_bush",
        "freeze",
        "stalagmite",
        "falling_block",
        "anvil",
        "falling_stalactite",
        "sting",
        "mob_attack",
        "mob_attack_no_aggro",
        "player_attack",
        "arrow",
        "trident",
        "mob_projectile",
        "fireworks",
        "fireball",
        "unattributed_fireball",
        "wither_skull",
        "thrown",
        "indirect_magic",
        "thorns",
        "explosion",
        "player_explosion",
        "sonic_boom",
        "bad_respawn_point",
        "outside_border",
        "generic_kill",
        // Added in MC 1.21.1:
        "wind_charge",
        "campfire",
        "spit",
    )

    private val MELEE_GROUP_TYPES: Set<String> = setOf(
        "mob_attack",
        "mob_attack_no_aggro",
        "player_attack",
    )

    private val ARROW_GROUP_TYPES: Set<String> = setOf(
        "arrow",
        "trident",
        "mob_projectile",
        "fireball",
        "unattributed_fireball",
        "wither_skull",
        "thrown",
        "wind_charge",
        "spit",
    )

    private val EXPLOSION_GROUP_TYPES: Set<String> = setOf(
        "explosion",
        "player_explosion",
    )

    private val KNOWN_SET: Set<String> = VANILLA_1_21_1_TYPES.toSet()

    /** Editor quick-pick subset of high-frequency special damage types. */
    val EDITOR_QUICK_TYPES: List<String> = listOf(
        "in_fire",
        "lava",
        "magic",
        "indirect_magic",
        "fall",
        "wither",
        "sonic_boom",
        "lightning_bolt",
        "wind_charge",
        "campfire",
        "spit",
        "dragon_breath",
        "freeze",
        "thorns",
        "generic",
    )

    fun isKnownVanillaType(path: String): Boolean = path in KNOWN_SET

    fun groupOf(path: String): Int = when (path) {
        in MELEE_GROUP_TYPES -> GROUP_MELEE
        in ARROW_GROUP_TYPES -> GROUP_ARROW
        in EXPLOSION_GROUP_TYPES -> GROUP_EXPLOSION
        else -> GROUP_NONE
    }

    fun sanitizePercent(raw: Float): Float =
        if (!raw.isFinite()) 0f else raw.coerceIn(MIN_PERCENT, MAX_PERCENT)

    fun percentToMultiplier(percent: Float): Float =
        max(0f, 1.0f - sanitizePercent(percent) / 100.0f)

    fun legacyCoarseToPercent(coarseResistance: Float): Float =
        sanitizePercent((coarseResistance - 1.0f) * 100.0f)

    fun normalizeKey(raw: String): String {
        val trimmed = raw.trim().lowercase()
        return trimmed.removePrefix("minecraft:")
    }

    fun sanitizeOverrides(overrides: Map<String, Float>): Map<String, Float> {
        if (overrides.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, Float>()
        for ((key, value) in overrides) {
            val normalized = normalizeKey(key)
            if (normalized.isEmpty() || normalized.length > 64) continue
            val pct = sanitizePercent(value)
            if (pct != 0f) {
                out[normalized] = pct
            }
        }
        return out
    }

    /**
     * Resolves the non-negative damage multiplier for an incoming hit:
     * 1. Exact per-type override (if present in [overrides]) takes priority.
     * 2. Known vanilla MC 1.21.1 damage type belonging to melee/arrow/explosion group uses that coarse resistance.
     * 3. Fallback category check (preserves exact legacy behavior for unknown/modded damage sources & null key).
     */
    fun multiplierFor(
        damageTypePath: String?,
        isProjectile: Boolean,
        isExplosion: Boolean,
        isLivingAttacker: Boolean,
        resistMelee: Float,
        resistArrow: Float,
        resistExplosion: Float,
        overrides: Map<String, Float>,
    ): Float {
        if (damageTypePath != null) {
            val normalized = normalizeKey(damageTypePath)
            val overridePct = overrides[normalized]
            if (overridePct != null) {
                return percentToMultiplier(overridePct)
            }
            when (groupOf(normalized)) {
                GROUP_ARROW -> return max(0f, 2.0f - resistArrow)
                GROUP_EXPLOSION -> return max(0f, 2.0f - resistExplosion)
                GROUP_MELEE -> return max(0f, 2.0f - resistMelee)
            }
            if (isKnownVanillaType(normalized)) {
                // Known non-grouped vanilla type (e.g., magic/fall/campfire) without override -> 1.0x.
                return 1.0f
            }
        }
        // Unknown/modded source or coarse-only query -> legacy priority (projectile -> explosion -> living melee).
        return max(
            0f,
            when {
                isProjectile -> 2.0f - resistArrow
                isExplosion -> 2.0f - resistExplosion
                isLivingAttacker -> 2.0f - resistMelee
                else -> 1.0f
            },
        )
    }
}
