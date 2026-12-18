package com.huashanlunjian.glbrender.stage.model

/**
 * Pure-JVM domain specifications and single-source-of-truth validation rules for staging verbs:
 * perception queries, movement/path/combat bounds, appearance/clip enums, and timer ids.
 */

object StagePerceptionSpec {
    const val DEFAULT_RANGE = 16.0
    const val MIN_RANGE = 1.0
    const val MAX_RANGE = 64.0
    const val TICKS_PER_DAY = 24000L

    /** Non-finite ranges collapse to `0.0` (empty scan); finite values clamp into `[MIN_RANGE, MAX_RANGE]`. */
    fun clampRange(range: Double): Double =
        if (!range.isFinite()) 0.0 else range.coerceIn(MIN_RANGE, MAX_RANGE)

    fun healthFraction(health: Float, maxHealth: Float): Double =
        if (maxHealth <= 0f) 0.0 else (health / maxHealth).toDouble().coerceIn(0.0, 1.0)

    fun timeOfDay(dayTime: Long): Long = Math.floorMod(dayTime, TICKS_PER_DAY)
}

enum class StagePathRepeat(val wireId: Int) {
    ONCE(0),
    LOOP(1),
    PING_PONG(2);

    companion object {
        fun parse(raw: String): StagePathRepeat = when (raw.trim().lowercase()) {
            "loop" -> LOOP
            "pingpong", "ping-pong" -> PING_PONG
            else -> ONCE
        }
    }
}

object StageMoveSpec {
    /** Default arrival radius matching `LocomotionController.ARRIVE_RADIUS`. */
    const val DEFAULT_ARRIVE_RADIUS = 1.5

    /** Default body turn duration matching `FacingMath.DEFAULT_FACE_TICKS`. */
    const val DEFAULT_FACE_TICKS = 10

    /** Upper bound on waypoints per path call so no caller can submit an unbounded route. */
    const val MAX_PATH_POINTS = 64

    const val DEFAULT_ATTACK_RANGE = 3.0
    const val MIN_ATTACK_RANGE = 0.5
    const val MAX_ATTACK_RANGE = 6.0

    /** Parses a raw `[[x, y, z], ...]` waypoint table, returning null if empty, oversized, or malformed. */
    fun parsePath(points: Array<DoubleArray>): List<StageVec3>? {
        if (points.isEmpty() || points.size > MAX_PATH_POINTS) return null
        val marks = ArrayList<StageVec3>(points.size)
        for (point in points) {
            if (point.size < 3 || !point[0].isFinite() || !point[1].isFinite() || !point[2].isFinite()) return null
            marks += StageVec3(point[0], point[1], point[2])
        }
        return marks
    }

    fun clampAttackRange(range: Double): Double? =
        if (!range.isFinite()) null else range.coerceIn(MIN_ATTACK_RANGE, MAX_ATTACK_RANGE)
}

enum class StageShadingMode(val code: Int) {
    PBR(0),
    VANILLA(1),
    UNLIT(2);

    companion object {
        fun parse(raw: String): StageShadingMode? = when (raw.trim().lowercase()) {
            "pbr" -> PBR
            "vanilla" -> VANILLA
            "unlit" -> UNLIT
            else -> null
        }
    }
}

enum class StageClipLoopMode(val code: Int) {
    LOOP(0),
    ONCE(1);

    companion object {
        fun parse(raw: String): StageClipLoopMode = when (raw.trim().lowercase()) {
            "once", "hold" -> ONCE
            else -> LOOP
        }
    }
}

object StageAppearanceSpec {
    const val OPAQUE_ALPHA = 0xFF000000.toInt()
    const val NO_TINT = -1
    const val SCALE_MIN = 0.01f
    const val SCALE_MAX = 16.0f
    const val MAX_YAW_OFFSET = 360f
    const val MAX_GROUND_OFFSET = 16f

    fun opaqueTint(rgb: Int): Int = (rgb and 0xFFFFFF) or OPAQUE_ALPHA

    fun clampScale(scale: Double): Float? =
        if (!scale.isFinite()) null else scale.toFloat().coerceIn(SCALE_MIN, SCALE_MAX)

    fun clampYawOffset(degrees: Double): Float? =
        if (!degrees.isFinite()) null else degrees.toFloat().coerceIn(-MAX_YAW_OFFSET, MAX_YAW_OFFSET)

    fun clampGroundOffset(blocks: Double): Float? =
        if (!blocks.isFinite()) null else blocks.toFloat().coerceIn(-MAX_GROUND_OFFSET, MAX_GROUND_OFFSET)
}

object StageTimerSpec {
    const val MAX_TIMER_ID = 64

    fun normalizeId(raw: String): String? {
        val key = raw.trim()
        return if (key.isEmpty()) null else key.take(MAX_TIMER_ID)
    }
}
