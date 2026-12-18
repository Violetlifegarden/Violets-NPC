package com.huashanlunjian.glbrender.npc.movement

import com.huashanlunjian.glbrender.npc.control.MoveState
import com.huashanlunjian.glbrender.npc.control.RouteMode
import com.huashanlunjian.glbrender.npc.control.Waypoint
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-JVM value types, policies, and universal contracts for NPC locomotion (Wave B1).
 *
 * Kept strictly free of Minecraft/NeoForge types so every rule and state transition is headless-testable
 * and reusable across AI goals, staging scripts, combat tactics (B2), and roles/jobs (B3).
 */

/** Built-in movement medium wire ids (matching CNPC `movementType`). */
object MovementMedia {
    const val GROUND = 0
    const val FLYING = 1
    const val SWIMMING = 2

    const val ID_GROUND = "ground"
    const val ID_FLYING = "flying"
    const val ID_SWIMMING = "swimming"
}

/** Built-in autonomous AI movement pattern wire ids (matching CNPC `movingType`). */
object MovementPatterns {
    const val STANDING = 0
    const val WANDERING = 1
    const val PATROL_PATH = 2

    const val ID_STANDING = "standing"
    const val ID_WANDERING = "wandering"
    const val ID_PATROL_PATH = "patrol_path"
}

/**
 * 4-mode idle stance policy (CNPC `standingType`).
 */
enum class StandingPolicy(val wireId: Int, val displayName: String) {
    /** Standard mob idle behavior: rotates body and head naturally toward players or random angles. */
    ROTATE_BODY(0, "Rotate Body"),

    /** Locks both body and head to the configured orientation yaw (defers while actively returning home). */
    FIXED_FACING(1, "Fixed Facing"),

    /** Actively watches nearby players at extended range, turning body + head toward them. */
    STALKING(2, "Stalking"),

    /** Keeps body fixed at the configured orientation yaw while letting the head track nearby players. */
    HEAD_ONLY(3, "Head Only"),
    ;

    fun allowsRandomLook(): Boolean = this == ROTATE_BODY

    fun allowsLookPlayer(lookPlayerEnabled: Boolean): Boolean = when (this) {
        FIXED_FACING -> false
        STALKING -> true
        ROTATE_BODY, HEAD_ONLY -> lookPlayerEnabled
    }

    fun locksBodyYaw(): Boolean = this == FIXED_FACING || this == HEAD_ONLY

    fun locksHeadYaw(): Boolean = this == FIXED_FACING

    fun lookRange(): Float = if (this == STALKING) STALKING_LOOK_RANGE else DEFAULT_LOOK_RANGE

    companion object {
        const val DEFAULT_LOOK_RANGE = 8.0f
        const val STALKING_LOOK_RANGE = 14.0f

        val DISPLAY_NAMES: Array<String> = entries.map { it.displayName }.toTypedArray()

        fun fromWireId(id: Int): StandingPolicy =
            entries.firstOrNull { it.wireId == id } ?: ROTATE_BODY
    }
}

/**
 * Pure-JVM fractional speed conversion profile.
 *
 * Units follow CNPC (`5.0 = 0.25` blocks/tick vanilla walking speed, `0.0 = stationary`, max `100.0`).
 * Maps cleanly onto MC 1.21.1 / NeoForge 21.1 attributes:
 * - `Attributes.MOVEMENT_SPEED`: `units / 20.0`
 * - `Attributes.FLYING_SPEED`: `(units / 20.0) * 2.0`
 * - `NeoForgeMod.SWIM_SPEED` (multiplier with vanilla base `1.0`): `(units / 5.0).coerceIn(0.0, 20.0)`
 */
@JvmInline
value class SpeedProfile(val speedUnits: Float) {
    val sanitizedUnits: Float
        get() = sanitize(speedUnits)

    val isStationary: Boolean
        get() = sanitizedUnits <= 0.0f

    val groundAttributeSpeed: Double
        get() = sanitizedUnits.toDouble() / UNITS_PER_GROUND_BLOCK

    val flyingAttributeSpeed: Double
        get() = groundAttributeSpeed * FLYING_SPEED_RATIO

    val swimSpeedMultiplier: Double
        get() = (sanitizedUnits.toDouble() / DEFAULT_SPEED_UNITS.toDouble()).coerceIn(0.0, MAX_SWIM_MULTIPLIER)

    companion object {
        const val DEFAULT_SPEED_UNITS = 5.0f
        const val MIN_SPEED_UNITS = 0.0f
        const val MAX_SPEED_UNITS = 100.0f
        private const val UNITS_PER_GROUND_BLOCK = 20.0
        private const val FLYING_SPEED_RATIO = 2.0
        private const val MAX_SWIM_MULTIPLIER = 20.0

        fun sanitize(raw: Float): Float =
            if (!raw.isFinite()) DEFAULT_SPEED_UNITS else raw.coerceIn(MIN_SPEED_UNITS, MAX_SPEED_UNITS)
    }
}

/**
 * Pure-JVM decision rule for item-use priority over right-click NPC interaction (CNPC-plus-Fix `InteractPriority`).
 */
object NpcInteractPolicy {
    /**
     * Returns `true` when an active usable item (bow, food, potion, shield, etc.) should take priority over
     * opening NPC dialogs or roles so aiming at an NPC does not interrupt eating/drawing a bow.
     */
    fun shouldYieldToItemUse(
        itemPriorityEnabled: Boolean,
        isSneaking: Boolean,
        isEditorItem: Boolean,
        hasUseAnimation: Boolean,
    ): Boolean = itemPriorityEnabled && !isSneaking && !isEditorItem && hasUseAnimation
}

/**
 * Pure-JVM configuration view for autonomous patrol pathing.
 */
data class PatrolPathConfig(
    val waypoints: List<Waypoint> = emptyList(),
    val mode: RouteMode = RouteMode.LOOP,
    val pauseTicks: Int = DEFAULT_PAUSE_TICKS,
) {
    fun coerced(): PatrolPathConfig = PatrolPathConfig(
        waypoints = waypoints.asSequence().filter { it.isFinite() }.take(MAX_WAYPOINTS).toList(),
        mode = mode,
        pauseTicks = pauseTicks.coerceIn(0, MAX_PAUSE_TICKS),
    )

    companion object {
        const val DEFAULT_PAUSE_TICKS = 20
        const val MAX_PAUSE_TICKS = 600
        const val MAX_WAYPOINTS = 64
    }
}

/**
 * Read-only runtime movement status snapshot exposed by [NpcMovementService].
 */
data class MovementSnapshot(
    val mediumId: String,
    val patternId: String,
    val standingPolicy: StandingPolicy,
    val speedUnits: Float,
    val isReturningHome: Boolean,
    val isPatrolling: Boolean,
    val patrolIndex: Int,
    val isPaused: Boolean,
    val controlMoveState: MoveState,
)

/**
 * Universal high-level NPC movement contract.
 *
 * Decouples Scripts, Combat Tactics (B2), Roles/Jobs (B3), and Freeze controllers from Minecraft's raw
 * `PathNavigation` / `MoveControl` implementation details.
 */
interface NpcMovementService {
    fun activeMediumId(): String
    fun activePatternId(): String
    fun standingPolicy(): StandingPolicy
    fun speedProfile(): SpeedProfile

    /** Global/per-NPC pause hook (ready for future freeze/cutscene systems without breaking callers). */
    fun isMovementPaused(): Boolean
    fun setMovementPaused(paused: Boolean)

    /** Issues an AI-level navigation request using the currently installed medium. */
    fun navigateTo(x: Double, y: Double, z: Double, speedScale: Double = 1.0): Boolean

    /** Stops active pathing and direct steering without dropping script leases. */
    fun stopActiveMovement()

    /** Triggers or cancels home return (e.g. forced return on B2 pursuit disengage). */
    fun requestReturnHome(forced: Boolean = false)
    fun cancelReturnHome()
    fun isReturningHome(): Boolean

    /** Normalizes orientation yaw into `[0, 360)`. */
    fun standingOrientationYaw(): Float

    fun snapshot(): MovementSnapshot

    companion object {
        fun normalizeOrientation(yaw: Float): Float {
            if (!yaw.isFinite()) return 0f
            var v = yaw % 360f
            if (v < 0f) v += 360f
            return min(359.99f, max(0f, v))
        }
    }
}
