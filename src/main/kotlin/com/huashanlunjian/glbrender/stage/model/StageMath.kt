package com.huashanlunjian.glbrender.stage.model

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-JVM 3D vector used across stage math, camera state machines, and path specs.
 * Kept free of Minecraft types so S0/S1 stay strictly headless-testable.
 */
data class StageVec3(val x: Double, val y: Double, val z: Double) {
    val isFinite: Boolean
        get() = x.isFinite() && y.isFinite() && z.isFinite()

    fun add(other: StageVec3): StageVec3 = StageVec3(x + other.x, y + other.y, z + other.z)

    fun add(dx: Double, dy: Double, dz: Double): StageVec3 = StageVec3(x + dx, y + dy, z + dz)

    fun subtract(other: StageVec3): StageVec3 = StageVec3(x - other.x, y - other.y, z - other.z)

    fun scale(factor: Double): StageVec3 = StageVec3(x * factor, y * factor, z * factor)

    fun lengthSquared(): Double = x * x + y * y + z * z

    fun length(): Double = sqrt(lengthSquared())

    fun dot(other: StageVec3): Double = x * other.x + y * other.y + z * other.z

    fun cross(other: StageVec3): StageVec3 = StageVec3(
        y * other.z - z * other.y,
        z * other.x - x * other.z,
        x * other.y - y * other.x,
    )

    fun normalize(): StageVec3 {
        val len = length()
        return if (len < 1e-12) ZERO else scale(1.0 / len)
    }

    fun lerp(target: StageVec3, t: Double): StageVec3 = StageVec3(
        StageMath.lerp(x, target.x, t),
        StageMath.lerp(y, target.y, t),
        StageMath.lerp(z, target.z, t),
    )

    companion object {
        val ZERO = StageVec3(0.0, 0.0, 0.0)
    }
}

/**
 * Shared math for staging: camera look angles, inverse view points, actor forward stepping, smoothstep easing,
 * angle wrapping, and hit-flash color blending. Pure JVM, zero Minecraft dependency.
 */
object StageMath {
    /**
     * Minecraft camera angles (degrees) for a camera at ([fromX], [fromY], [fromZ]) aimed at ([toX], [toY], [toZ]):
     * `[0]` is yaw (0 = south / +Z, 90 = west / -X, -90 = east / +X) and `[1]` is pitch (+90 = straight down).
     */
    fun lookAngles(
        fromX: Double,
        fromY: Double,
        fromZ: Double,
        toX: Double,
        toY: Double,
        toZ: Double,
    ): DoubleArray {
        val dx = toX - fromX
        val dy = toY - fromY
        val dz = toZ - fromZ
        val horizontal = sqrt(dx * dx + dz * dz)
        val yaw = Math.toDegrees(atan2(dz, dx)) - 90.0
        val pitch = -Math.toDegrees(atan2(dy, horizontal))
        return doubleArrayOf(yaw, pitch)
    }

    fun lookAngles(from: StageVec3, to: StageVec3): DoubleArray =
        lookAngles(from.x, from.y, from.z, to.x, to.y, to.z)

    /** The point one block along the Minecraft view direction; the inverse of [lookAngles]. */
    fun lookPoint(eye: StageVec3, yawDegrees: Float, pitchDegrees: Float): StageVec3 {
        val yaw = Math.toRadians(yawDegrees.toDouble())
        val pitch = Math.toRadians(pitchDegrees.toDouble())
        val horizontal = cos(pitch)
        return eye.add(-sin(yaw) * horizontal, -sin(pitch), cos(yaw) * horizontal)
    }

    /** Target point [blocks] ahead of ([x], [y], [z]) along Minecraft horizontal yaw ([bodyYawDegrees]). */
    fun forwardStep(x: Double, y: Double, z: Double, bodyYawDegrees: Double, blocks: Double): StageVec3 {
        val yaw = Math.toRadians(bodyYawDegrees)
        return StageVec3(x - sin(yaw) * blocks, y, z + cos(yaw) * blocks)
    }

    fun lerp(from: Double, to: Double, t: Double): Double = from + (to - from) * t

    fun lerp(from: Float, to: Float, t: Float): Float = from + (to - from) * t

    /** Smoothstep: glides start and stop without a visible snap at either end. */
    fun easeSmoothstep(t: Double): Double {
        val x = t.coerceIn(0.0, 1.0)
        return x * x * (3.0 - 2.0 * x)
    }

    /** Wraps an angle in degrees into `[-180, 180)`, matching Minecraft's `Mth.wrapDegrees`. */
    fun wrapDegrees(degrees: Double): Double {
        var value = degrees % 360.0
        if (value >= 180.0) value -= 360.0
        if (value < -180.0) value += 360.0
        return value
    }

    fun wrapDegrees(degrees: Float): Float = wrapDegrees(degrees.toDouble()).toFloat()

    /**
     * Linearly blends [baseArgb]'s RGB channels toward [targetRgb] (`0xRRGGBB`) by [strength] (`0..1`),
     * preserving [baseArgb]'s alpha channel.
     */
    fun blendRgb(baseArgb: Int, targetRgb: Int, strength: Double): Int {
        val factor = strength.coerceIn(0.0, 1.0)
        val alpha = (baseArgb ushr 24) and 0xFF
        fun channel(shift: Int): Int {
            val from = (baseArgb ushr shift) and 0xFF
            val to = (targetRgb ushr shift) and 0xFF
            return (from + (to - from) * factor).toInt().coerceIn(0, 255)
        }
        return (alpha shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
}
