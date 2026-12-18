package com.huashanlunjian.glbrender.npc.combat

import com.huashanlunjian.glbrender.npc.control.Waypoint
import java.util.UUID
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-JVM combat tactics, threat tracking, pursuit limits, sight guard, signed knockback,
 * 1.21.1 rectangular hitbox math, corpse rules, and monotonic respawn timer math (Wave B2).
 *
 * Strictly zero Minecraft/NeoForge imports so every algorithm is headless-testable.
 */

/** Built-in tactical combat strategy wire ids (extensible via `TacticalStrategyRegistry`). */
object TacticalTypes {
    const val DEFAULT = 0
    const val DODGE = 1
    const val ORBIT = 2

    const val ID_DEFAULT = "default"
    const val ID_DODGE = "dodge"
    const val ID_ORBIT = "orbit"

    const val DEFAULT_RADIUS = 6
    const val MIN_RADIUS = 2
    const val MAX_RADIUS = 32
}

/**
 * Pure-JVM tactical geometry helpers shared by built-in and addon combat tactics.
 */
object TacticalMath {
    /**
     * Computes a lateral dodge/zigzag destination perpendicular to the vector from [target] to [npc],
     * optionally backing off when closer than [preferredRadius].
     */
    fun computeDodgePoint(
        npcX: Double,
        npcY: Double,
        npcZ: Double,
        targetX: Double,
        targetZ: Double,
        preferredRadius: Double,
        stepDistance: Double,
        strafeSign: Int,
    ): Waypoint {
        val dx = npcX - targetX
        val dz = npcZ - targetZ
        val dist = sqrt(dx * dx + dz * dz)
        val nx: Double
        val nz: Double
        if (dist < 1e-4) {
            nx = 1.0
            nz = 0.0
        } else {
            nx = dx / dist
            nz = dz / dist
        }
        val sign = if (strafeSign >= 0) 1.0 else -1.0
        // Perpendicular tangent vector (-nz, nx) blended with outward push when too close.
        val perpX = -nz * sign
        val perpZ = nx * sign
        val radialBias = if (dist < preferredRadius * 0.85) 0.65 else if (dist > preferredRadius * 1.35) -0.4 else 0.0
        val dirX = perpX + nx * radialBias
        val dirZ = perpZ + nz * radialBias
        val len = sqrt(dirX * dirX + dirZ * dirZ).coerceAtLeast(1e-4)
        return Waypoint(
            npcX + (dirX / len) * stepDistance,
            npcY,
            npcZ + (dirZ / len) * stepDistance,
        )
    }

    /**
     * Computes the next orbital waypoint around `(targetX, targetZ)` stepped by `±stepDegrees`
     * (default `15°`, matching CNPC `OrbitTarget`) at [orbitRadius].
     */
    fun computeOrbitPoint(
        npcX: Double,
        npcY: Double,
        npcZ: Double,
        targetX: Double,
        targetZ: Double,
        orbitRadius: Double,
        clockwise: Boolean,
        stepDegrees: Double = 15.0,
    ): Waypoint {
        val currentAngle = atan2(npcZ - targetZ, npcX - targetX)
        val deltaRad = (stepDegrees * PI / 180.0) * if (clockwise) 1.0 else -1.0
        val nextAngle = currentAngle + deltaRad
        val r = orbitRadius.coerceAtLeast(1.5)
        return Waypoint(
            targetX + cos(nextAngle) * r,
            npcY,
            targetZ + sin(nextAngle) * r,
        )
    }
}

/**
 * Pure-JVM damage-weighted combat threat tracker (clean CNPC `CombatHandler`).
 *
 * Accumulates damage dealt by each aggressor UUID, re-evaluates top threat every [REEVAL_INTERVAL_TICKS] ticks,
 * and resets automatically after [COMBAT_RESET_TICKS] ticks without combat activity.
 */
class NpcThreatTracker {
    private val threatByAttacker = LinkedHashMap<UUID, Float>()
    private var lastActivityTick: Long = Long.MIN_VALUE
    private var lastReevalTick: Long = Long.MIN_VALUE

    var inCombat: Boolean = false
        private set

    fun recordDamage(attackerId: UUID, amount: Float, gameTick: Long) {
        if (!amount.isFinite() || amount <= 0f) return
        threatByAttacker[attackerId] = (threatByAttacker[attackerId] ?: 0f) + amount
        lastActivityTick = gameTick
        inCombat = true
    }

    fun markCombatActivity(gameTick: Long) {
        lastActivityTick = gameTick
        inCombat = true
    }

    fun threatOf(attackerId: UUID): Float = threatByAttacker[attackerId] ?: 0f

    fun hasThreatEntries(): Boolean = threatByAttacker.isNotEmpty()

    /**
     * Advances the tracker by one server tick. Returns `true` when the caller should re-evaluate its active
     * target against [highestThreat], or clears the table automatically if combat timed out.
     */
    fun tick(gameTick: Long, hasActiveTarget: Boolean): Boolean {
        if (hasActiveTarget) {
            if (!inCombat) {
                inCombat = true
                lastActivityTick = gameTick
            } else if (lastActivityTick == Long.MIN_VALUE) {
                lastActivityTick = gameTick
            }
        }
        if (!inCombat) return false
        if (!hasActiveTarget && lastActivityTick != Long.MIN_VALUE && gameTick - lastActivityTick >= COMBAT_RESET_TICKS) {
            reset()
            return false
        }
        if (threatByAttacker.isEmpty()) return false
        if (lastReevalTick == Long.MIN_VALUE || gameTick - lastReevalTick >= REEVAL_INTERVAL_TICKS) {
            lastReevalTick = gameTick
            return true
        }
        return false
    }

    /** Returns the highest-threat eligible attacker UUID, pruning any ineligible entries lazily. */
    fun highestThreat(isEligible: (UUID) -> Boolean): UUID? {
        var bestId: UUID? = null
        var bestThreat = -1f
        val iter = threatByAttacker.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (!isEligible(entry.key)) {
                iter.remove()
                continue
            }
            if (entry.value > bestThreat) {
                bestThreat = entry.value
                bestId = entry.key
            }
        }
        return bestId
    }

    fun reset() {
        threatByAttacker.clear()
        inCombat = false
        lastActivityTick = Long.MIN_VALUE
        lastReevalTick = Long.MIN_VALUE
    }

    companion object {
        const val REEVAL_INTERVAL_TICKS = 10L
        const val COMBAT_RESET_TICKS = 40L
    }
}

/**
 * Pure-JVM pursuit radius & anti-reaggro disengage policy (CNPC-plus-Fix 1.21.1 `PursuitLimit`).
 */
class NpcPursuitPolicy {
    private var disengageUntilTick: Long = Long.MIN_VALUE

    fun isDisengaging(gameTick: Long): Boolean =
        disengageUntilTick != Long.MIN_VALUE && gameTick < disengageUntilTick

    fun triggerDisengage(gameTick: Long, lockoutTicks: Long = DEFAULT_DISENGAGE_LOCKOUT_TICKS) {
        disengageUntilTick = gameTick + lockoutTicks.coerceAtLeast(1L)
    }

    fun clearDisengage() {
        disengageUntilTick = Long.MIN_VALUE
    }

    companion object {
        const val DEFAULT_PURSUIT_RADIUS = 32
        const val MIN_PURSUIT_RADIUS = 4
        const val MAX_PURSUIT_RADIUS = 128
        const val DEFAULT_DISENGAGE_LOCKOUT_TICKS = 60L

        fun isOutsideRadius(
            limited: Boolean,
            radius: Int,
            homeX: Double,
            homeY: Double,
            homeZ: Double,
            targetX: Double,
            targetY: Double,
            targetZ: Double,
        ): Boolean {
            if (!limited) return false
            val r = radius.coerceAtLeast(0).toDouble()
            val dx = targetX - homeX
            val dy = targetY - homeY
            val dz = targetZ - homeZ
            return dx * dx + dy * dy + dz * dz > r * r
        }
    }
}

/**
 * Pure-JVM pre-raycast sight guard preventing NaN/Infinity infinite loops and excessive range checks
 * (replaces CNPC-plus-Fix 1.21.1's unwired `NpcSightGuard`).
 */
object NpcSightPolicy {
    const val DEFAULT_MAX_SIGHT_RANGE = 128.0

    fun canTraceSight(
        fromX: Double,
        fromY: Double,
        fromZ: Double,
        toX: Double,
        toY: Double,
        toZ: Double,
        maxRange: Double = DEFAULT_MAX_SIGHT_RANGE,
    ): Boolean {
        if (!fromX.isFinite() || !fromY.isFinite() || !fromZ.isFinite()) return false
        if (!toX.isFinite() || !toY.isFinite() || !toZ.isFinite()) return false
        val dx = toX - fromX
        val dy = toY - fromY
        val dz = toZ - fromZ
        return dx * dx + dy * dy + dz * dz <= maxRange * maxRange
    }
}

/**
 * Signed melee knockback impulse vector (`[-10, 10]`):
 * - Positive values push the target away with gentle upward lift `0.1 + kb * 0.04`.
 * - Negative values pull the target inward toward the attacker.
 * - Zero produces no additional impulse.
 */
data class KnockbackImpulse(val vx: Double, val vy: Double, val vz: Double)

object SignedKnockbackMath {
    const val MIN_KNOCKBACK = -10
    const val MAX_KNOCKBACK = 10

    fun computeImpulse(
        knockback: Int,
        attackerX: Double,
        attackerZ: Double,
        targetX: Double,
        targetZ: Double,
        targetKnockbackResistance: Double = 0.0,
    ): KnockbackImpulse? {
        val kb = knockback.coerceIn(MIN_KNOCKBACK, MAX_KNOCKBACK)
        if (kb == 0) return null
        val scale = (1.0 - targetKnockbackResistance.coerceIn(0.0, 1.0))
        if (scale <= 1e-4) return null
        val dx = targetX - attackerX
        val dz = targetZ - attackerZ
        val dist = sqrt(dx * dx + dz * dz)
        if (dist < 1e-4) return null
        val nx = dx / dist
        val nz = dz / dist
        val horizStrength = kb * 0.4 * scale
        val lift = if (kb > 0) (0.1 + kb * 0.04) * scale else (0.06 * scale)
        return KnockbackImpulse(nx * horizStrength, lift, nz * horizStrength)
    }
}

/**
 * Pure-JVM rectangular hitbox configuration designed for MC 1.21.1's final record `EntityDimensions` +
 * entity-level `makeBoundingBox()` override (eliminating CNPC-plus-Fix 1.21.1's WeakHashMap ID race).
 */
data class HitboxSpec(
    val state: Int = STATE_NORMAL,
    val width: Float = 0f,
    val length: Float = 0f,
    val height: Float = 0f,
) {
    fun coerced(): HitboxSpec = HitboxSpec(
        state = state.coerceIn(STATE_NORMAL, STATE_SOLID),
        width = sanitizeAxis(width),
        length = sanitizeAxis(length),
        height = sanitizeAxis(height),
    )

    fun isAuto(): Boolean = state == STATE_NORMAL && width <= 0f && length <= 0f && height <= 0f

    fun isDisabled(): Boolean = state == STATE_NONE

    fun resolve(nativeWidth: Float, nativeHeight: Float, scale: Float = 1.0f): ResolvedHitbox {
        val safeNativeW = nativeWidth.coerceAtLeast(MIN_AXIS)
        val safeNativeH = nativeHeight.coerceAtLeast(MIN_AXIS)
        val safeScale = if (scale.isFinite() && scale > 0f) scale else 1.0f
        if (state == STATE_NONE) {
            return ResolvedHitbox(
                dimensionsWidth = COLLAPSED_WIDTH,
                dimensionsHeight = safeNativeH,
                halfX = COLLAPSED_WIDTH * 0.5,
                halfZ = COLLAPSED_WIDTH * 0.5,
                height = safeNativeH.toDouble(),
                eyeHeightRatio = 1.0f,
                pickable = false,
                pushable = false,
                requiredEntityRadius = 0.0,
            )
        }
        val xAxis = if (width > 0f) width * safeScale else safeNativeW
        val zAxis = if (length > 0f) length * safeScale else safeNativeW
        val yAxis = if (height > 0f) height * safeScale else safeNativeH
        val bbWidth = max(xAxis, zAxis)
        val eyeRatio = (yAxis / safeNativeH).coerceIn(0.1f, 20f)
        val maxHalf = max(xAxis, zAxis) * 0.5
        val radiusNeeded = if (maxHalf > VANILLA_ENTITY_RADIUS) maxHalf else 0.0
        return ResolvedHitbox(
            dimensionsWidth = bbWidth,
            dimensionsHeight = yAxis,
            halfX = xAxis * 0.5,
            halfZ = zAxis * 0.5,
            height = yAxis.toDouble(),
            eyeHeightRatio = eyeRatio,
            pickable = true,
            pushable = state != STATE_NONE,
            requiredEntityRadius = radiusNeeded,
        )
    }

    companion object {
        const val STATE_NORMAL = 0
        const val STATE_NONE = 1
        const val STATE_SOLID = 2

        const val MAX_AXIS = 100.0f
        const val COLLAPSED_WIDTH = 1.0E-5f
        private const val MIN_AXIS = 0.05f
        private const val VANILLA_ENTITY_RADIUS = 2.0

        val STATE_OPTIONS = arrayOf("Normal", "None", "Solid")

        fun sanitizeAxis(v: Float): Float =
            if (!v.isFinite() || v <= 0f) 0f else v.coerceIn(0f, MAX_AXIS)
    }
}

data class ResolvedHitbox(
    val dimensionsWidth: Float,
    val dimensionsHeight: Float,
    val halfX: Double,
    val halfZ: Double,
    val height: Double,
    val eyeHeightRatio: Float,
    val pickable: Boolean,
    val pushable: Boolean,
    val requiredEntityRadius: Double,
)

/**
 * Pure-JVM resting-corpse and monotonic respawn timer rules.
 */
object RestingCorpsePolicy {
    const val DEFAULT_HIDE_DELAY_TICKS = 20
    const val MAX_HIDE_DELAY_TICKS = 1200

    fun isRestingCorpse(isDead: Boolean, respawns: Boolean, corpseNoCollision: Boolean): Boolean =
        isDead && respawns && corpseNoCollision

    fun shouldHideCorpse(hideKilledBody: Boolean, deathTicks: Int, hideDelayTicks: Int): Boolean =
        hideKilledBody && deathTicks >= hideDelayTicks.coerceIn(0, MAX_HIDE_DELAY_TICKS)
}

object RespawnClockMath {
    const val TICKS_PER_SECOND = 20L

    fun computeDueTick(diedAtTick: Long, respawnSeconds: Int): Long =
        diedAtTick + respawnSeconds.coerceAtLeast(0).toLong() * TICKS_PER_SECOND

    fun isReadyToRespawn(currentTick: Long, dueTick: Long, spawnAllowedNow: Boolean): Boolean =
        dueTick > 0L && currentTick >= dueTick && spawnAllowedNow
}

/**
 * Extended NPC loot drop modes (Wave B2).
 */
object LootModes {
    const val NORMAL = 0
    const val AT_FEET = 1
    const val SPREAD = 2
    const val BURST = 3

    val OPTIONS = arrayOf("Normal", "At Feet", "Spread", "Burst")
}
