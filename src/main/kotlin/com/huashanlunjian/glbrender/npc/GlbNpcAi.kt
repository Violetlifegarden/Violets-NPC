package com.huashanlunjian.glbrender.npc

import com.huashanlunjian.glbrender.npc.control.RouteMode
import com.huashanlunjian.glbrender.npc.control.Waypoint
import com.huashanlunjian.glbrender.npc.movement.MovementMedia
import com.huashanlunjian.glbrender.npc.movement.MovementPatterns
import com.huashanlunjian.glbrender.npc.movement.NpcMovementService
import com.huashanlunjian.glbrender.npc.movement.PatrolPathConfig
import com.huashanlunjian.glbrender.npc.movement.ReturnHomeConfig
import com.huashanlunjian.glbrender.npc.movement.SpeedProfile
import com.huashanlunjian.glbrender.npc.movement.StandingPolicy
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.Tag
import kotlin.math.roundToInt

/**
 * The NPC's AI-tab block as one value object, mirroring CustomNPC's `DataAI` fields plus Wave B1's
 * universal movement configuration (movement medium, movement pattern, standing policy, fractional speed,
 * patrol waypoints, smooth return-home, and item-use interact priority).
 *
 * Like [GlbNpcStats] it is a plain mutable holder — the editor mutates a local copy and commits it in one
 * [com.huashanlunjian.glbrender.npc.net.SetAiPacket], the server stores the canonical copy in [GlbNpcConfig.ai]
 * (synced through a single `COMPOUND_TAG` accessor), and [GlbNpc.applyAi] pushes it onto navigation/attributes.
 *
 * Units and defaults follow CNPC: `moveSpeed` is in CNPC units where `groundAttribute = speed / 20.0` (5 -> 0.25),
 * and `walkingRange` is the block radius the NPC may roam from its home position before returning.
 */
data class GlbNpcAi(
    /** [DOOR_BREAK] / [DOOR_OPEN] / [DOOR_DISABLED] (CNPC `doorInteract`). */
    var doorMode: Int = DOOR_DISABLED,
    /** [SHELTER_DARKNESS] / [SHELTER_SUNLIGHT] / [SHELTER_DISABLED] (CNPC `findShelter`). */
    var shelter: Int = SHELTER_DISABLED,
    /** Avoid water tiles through a pathfinding malus, like an enderman (CNPC `avoidsWater`). */
    var avoidsWater: Boolean = false,
    /** Walk back to the spawn position when outside [walkingRange] (CNPC `returnToStart`). */
    var returnToStart: Boolean = true,
    /** Leap at nearby attack targets in small jumps, wolf-style (CNPC `canLeap`). */
    var leapAtTarget: Boolean = false,
    /** Let the first passenger steer the NPC (CNPC `mountControl`). */
    var mountControl: Boolean = false,
    /** Block radius the NPC may wander from its home position before returning. */
    var walkingRange: Int = 10,
    /** Legacy integer movement speed in CNPC units (`MOVEMENT_SPEED = moveSpeed / 20.0`). */
    var moveSpeed: Int = 5,
    /** Movement medium wire id ([MovementMedia.GROUND] / [MovementMedia.FLYING] / [MovementMedia.SWIMMING]). */
    var movementMedium: Int = MovementMedia.GROUND,
    /** Autonomous AI movement pattern wire id ([MovementPatterns.STANDING] / [WANDERING] / [PATROL_PATH]). */
    var movingType: Int = MovementPatterns.WANDERING,
    /** 4-mode idle stance policy wire id ([StandingPolicy]). */
    var standingType: Int = StandingPolicy.ROTATE_BODY.wireId,
    /** Fixed yaw in `[0, 360)` used by [StandingPolicy.FIXED_FACING] and [StandingPolicy.HEAD_ONLY]. */
    var orientation: Float = 0.0f,
    /** Fractional speed in CNPC units `[0, 100]`; `Float.NaN` inherits integer [moveSpeed]. */
    var moveSpeedFloat: Float = Float.NaN,
    /** Patrol route traversal mode wire id ([RouteMode.ONCE] / [LOOP] / [PINGPONG]). */
    var movingPattern: Int = RouteMode.LOOP.wireId,
    /** Ticks to pause at each patrol waypoint (`0..600`). */
    var movingPause: Int = PatrolPathConfig.DEFAULT_PAUSE_TICKS,
    /** Waypoints traversed when [movingType] is [MovementPatterns.PATROL_PATH]. */
    var movingPath: List<Waypoint> = emptyList(),
    /** Enable smooth surface-projected damped arrival when returning home. */
    var smoothReturn: Boolean = true,
    /** Seconds before an obstructed return-home falls back to snapping home (`1..3600`). */
    var returnTimeoutSeconds: Int = DEFAULT_RETURN_TIMEOUT_SECONDS,
    /** Yield right-click interaction to usable items (bows/food/potions) unless sneaking. */
    var interactItemPriority: Boolean = true,
) {
    fun copyAi(): GlbNpcAi = copy(movingPath = movingPath.toList())

    /** Effective fractional speed in CNPC units (`[0, 100]`). */
    fun effectiveMoveSpeed(): Float =
        if (moveSpeedFloat.isFinite()) SpeedProfile.sanitize(moveSpeedFloat)
        else SpeedProfile.sanitize(moveSpeed.toFloat())

    /** Updates fractional speed and keeps legacy integer [moveSpeed] in sync. */
    fun setFractionalSpeed(units: Float) {
        val sanitized = SpeedProfile.sanitize(units)
        moveSpeedFloat = sanitized
        moveSpeed = sanitized.roundToInt().coerceIn(0, MAX_MOVE_SPEED)
    }

    fun speedProfile(): SpeedProfile = SpeedProfile(effectiveMoveSpeed())

    fun standingPolicy(): StandingPolicy = StandingPolicy.fromWireId(standingType)

    fun patrolConfig(): PatrolPathConfig = PatrolPathConfig(
        waypoints = movingPath,
        mode = RouteMode.fromWireId(movingPattern),
        pauseTicks = movingPause,
    ).coerced()

    fun returnHomeConfig(): ReturnHomeConfig = ReturnHomeConfig(
        smoothArrival = smoothReturn,
        timeoutTicks = returnTimeoutSeconds.coerceIn(MIN_RETURN_TIMEOUT_SECONDS, MAX_RETURN_TIMEOUT_SECONDS) * 20,
    )

    fun toTag(): CompoundTag = CompoundTag().also { tag ->
        tag.putInt(KEY_DOOR_MODE, doorMode)
        tag.putInt(KEY_SHELTER, shelter)
        tag.putBoolean(KEY_AVOIDS_WATER, avoidsWater)
        tag.putBoolean(KEY_RETURN_TO_START, returnToStart)
        tag.putBoolean(KEY_LEAP_AT_TARGET, leapAtTarget)
        tag.putBoolean(KEY_MOUNT_CONTROL, mountControl)
        tag.putInt(KEY_WALKING_RANGE, walkingRange)
        tag.putInt(KEY_MOVE_SPEED, moveSpeed)
        tag.putInt(KEY_MOVEMENT_MEDIUM, movementMedium)
        tag.putInt(KEY_MOVING_TYPE, movingType)
        tag.putInt(KEY_STANDING_TYPE, standingType)
        tag.putFloat(KEY_ORIENTATION, orientation)
        if (moveSpeedFloat.isFinite()) {
            tag.putFloat(KEY_MOVE_SPEED_FLOAT, moveSpeedFloat)
        }
        tag.putInt(KEY_MOVING_PATTERN, movingPattern)
        tag.putInt(KEY_MOVING_PAUSE, movingPause)
        if (movingPath.isNotEmpty()) {
            val list = ListTag()
            for (point in movingPath) {
                if (!point.isFinite()) continue
                list.add(CompoundTag().also { entry ->
                    entry.putDouble(KEY_WP_X, point.x)
                    entry.putDouble(KEY_WP_Y, point.y)
                    entry.putDouble(KEY_WP_Z, point.z)
                })
            }
            tag.put(KEY_MOVING_PATH, list)
        }
        tag.putBoolean(KEY_SMOOTH_RETURN, smoothReturn)
        tag.putInt(KEY_RETURN_TIMEOUT_SECONDS, returnTimeoutSeconds)
        tag.putBoolean(KEY_INTERACT_ITEM_PRIORITY, interactItemPriority)
    }

    /** Server-side clamp applied to every packet-carried copy, so a bad client cannot write out-of-range values. */
    fun coerced(): GlbNpcAi {
        val clampedIntSpeed = moveSpeed.coerceIn(0, MAX_MOVE_SPEED)
        val clampedFloatSpeed = if (moveSpeedFloat.isFinite()) SpeedProfile.sanitize(moveSpeedFloat) else Float.NaN
        val syncedIntSpeed = if (clampedFloatSpeed.isFinite()) {
            clampedFloatSpeed.roundToInt().coerceIn(0, MAX_MOVE_SPEED)
        } else {
            clampedIntSpeed
        }
        val cleanPath = movingPath.asSequence()
            .filter { it.isFinite() }
            .take(PatrolPathConfig.MAX_WAYPOINTS)
            .toList()
        return copy(
            doorMode = doorMode.coerceIn(DOOR_BREAK, DOOR_DISABLED),
            shelter = shelter.coerceIn(SHELTER_DARKNESS, SHELTER_DISABLED),
            walkingRange = walkingRange.coerceIn(1, MAX_WALKING_RANGE),
            moveSpeed = syncedIntSpeed,
            movementMedium = movementMedium.coerceAtLeast(0),
            movingType = movingType.coerceAtLeast(0),
            standingType = StandingPolicy.fromWireId(standingType).wireId,
            orientation = NpcMovementService.normalizeOrientation(orientation),
            moveSpeedFloat = clampedFloatSpeed,
            movingPattern = RouteMode.fromWireId(movingPattern).wireId,
            movingPause = movingPause.coerceIn(0, PatrolPathConfig.MAX_PAUSE_TICKS),
            movingPath = cleanPath,
            returnTimeoutSeconds = returnTimeoutSeconds.coerceIn(MIN_RETURN_TIMEOUT_SECONDS, MAX_RETURN_TIMEOUT_SECONDS),
        )
    }

    /** The `MOVEMENT_SPEED` attribute value for the active speed (`effectiveMoveSpeed() / 20.0`). */
    fun movementSpeed(): Double = speedProfile().groundAttributeSpeed

    companion object {
        // doorMode values (CustomNPC DataAI.doorInteract).
        const val DOOR_BREAK = 0
        const val DOOR_OPEN = 1
        const val DOOR_DISABLED = 2

        // shelter values (CustomNPC DataAI.findShelter).
        const val SHELTER_DARKNESS = 0
        const val SHELTER_SUNLIGHT = 1
        const val SHELTER_DISABLED = 2

        const val MAX_WALKING_RANGE = 100
        const val MAX_MOVE_SPEED = 100
        const val DEFAULT_RETURN_TIMEOUT_SECONDS = 30
        const val MIN_RETURN_TIMEOUT_SECONDS = 1
        const val MAX_RETURN_TIMEOUT_SECONDS = 3600

        val DOOR_OPTIONS = arrayOf("Break", "Open", "Disabled")
        val SHELTER_OPTIONS = arrayOf("Darkness", "Sunlight", "Disabled")
        val MOVEMENT_TYPE_OPTIONS = arrayOf("Standing", "Wandering", "Patrol Path")
        val MOVEMENT_MEDIUM_OPTIONS = arrayOf("Ground", "Flying", "Swimming")
        val PATROL_MODE_OPTIONS = arrayOf("Once", "Loop", "Ping-Pong")

        /** Parses an AI compound, merging over defaults so an empty/older tag never silently disables return-home. */
        fun fromTag(tag: CompoundTag): GlbNpcAi {
            val merged = GlbNpcAi().toTag().also { it.merge(tag) }
            val floatSpeed = if (tag.contains(KEY_MOVE_SPEED_FLOAT, Tag.TAG_ANY_NUMERIC.toInt())) {
                tag.getFloat(KEY_MOVE_SPEED_FLOAT)
            } else {
                Float.NaN
            }
            val waypoints = if (tag.contains(KEY_MOVING_PATH, Tag.TAG_LIST.toInt())) {
                val rawList = tag.getList(KEY_MOVING_PATH, Tag.TAG_COMPOUND.toInt())
                buildList(minOf(rawList.size, PatrolPathConfig.MAX_WAYPOINTS)) {
                    for (i in 0 until minOf(rawList.size, PatrolPathConfig.MAX_WAYPOINTS)) {
                        val entry = rawList.getCompound(i)
                        val wp = Waypoint(
                            entry.getDouble(KEY_WP_X),
                            entry.getDouble(KEY_WP_Y),
                            entry.getDouble(KEY_WP_Z),
                        )
                        if (wp.isFinite()) add(wp)
                    }
                }
            } else {
                emptyList()
            }
            return GlbNpcAi(
                doorMode = merged.getInt(KEY_DOOR_MODE),
                shelter = merged.getInt(KEY_SHELTER),
                avoidsWater = merged.getBoolean(KEY_AVOIDS_WATER),
                returnToStart = merged.getBoolean(KEY_RETURN_TO_START),
                leapAtTarget = merged.getBoolean(KEY_LEAP_AT_TARGET),
                mountControl = merged.getBoolean(KEY_MOUNT_CONTROL),
                walkingRange = merged.getInt(KEY_WALKING_RANGE),
                moveSpeed = merged.getInt(KEY_MOVE_SPEED),
                movementMedium = merged.getInt(KEY_MOVEMENT_MEDIUM),
                movingType = merged.getInt(KEY_MOVING_TYPE),
                standingType = merged.getInt(KEY_STANDING_TYPE),
                orientation = merged.getFloat(KEY_ORIENTATION),
                moveSpeedFloat = floatSpeed,
                movingPattern = merged.getInt(KEY_MOVING_PATTERN),
                movingPause = merged.getInt(KEY_MOVING_PAUSE),
                movingPath = waypoints,
                smoothReturn = merged.getBoolean(KEY_SMOOTH_RETURN),
                returnTimeoutSeconds = merged.getInt(KEY_RETURN_TIMEOUT_SECONDS),
                interactItemPriority = merged.getBoolean(KEY_INTERACT_ITEM_PRIORITY),
            )
        }

        private const val KEY_DOOR_MODE = "DoorMode"
        private const val KEY_SHELTER = "Shelter"
        private const val KEY_AVOIDS_WATER = "AvoidsWater"
        private const val KEY_RETURN_TO_START = "ReturnToStart"
        private const val KEY_LEAP_AT_TARGET = "LeapAtTarget"
        private const val KEY_MOUNT_CONTROL = "MountControl"
        private const val KEY_WALKING_RANGE = "WalkingRange"
        private const val KEY_MOVE_SPEED = "MoveSpeed"
        private const val KEY_MOVEMENT_MEDIUM = "MovementMedium"
        private const val KEY_MOVING_TYPE = "MovingType"
        private const val KEY_STANDING_TYPE = "StandingType"
        private const val KEY_ORIENTATION = "Orientation"
        private const val KEY_MOVE_SPEED_FLOAT = "MoveSpeedFloat"
        private const val KEY_MOVING_PATTERN = "MovingPattern"
        private const val KEY_MOVING_PAUSE = "MovingPause"
        private const val KEY_MOVING_PATH = "MovingPath"
        private const val KEY_WP_X = "X"
        private const val KEY_WP_Y = "Y"
        private const val KEY_WP_Z = "Z"
        private const val KEY_SMOOTH_RETURN = "SmoothReturn"
        private const val KEY_RETURN_TIMEOUT_SECONDS = "ReturnTimeoutSec"
        private const val KEY_INTERACT_ITEM_PRIORITY = "InteractItemPriority"
    }
}
