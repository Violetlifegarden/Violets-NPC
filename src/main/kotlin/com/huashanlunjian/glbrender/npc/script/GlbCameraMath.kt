package com.huashanlunjian.glbrender.npc.script

/**
 * Camera math shared by the server-side camera verbs and the client-side controller. Deliberately free of Minecraft
 * types so `scriptSelfTest` can check the angles without a game.
 *
 * A scripted shot is stored as "eye point + look-at point", not as yaw/pitch: interpolating two look points keeps the
 * shot on target even when the two directions straddle the ±180° yaw seam, which interpolating angles does not.
 */
object GlbCameraMath {

    /**
     * Minecraft camera angles (degrees) for a camera at ([fromX], [fromY], [fromZ]) aimed at ([toX], [toY], [toZ]):
     * `[0]` is yaw (0 = south / +Z, -90 = east / +X) and `[1]` is pitch (+90 = straight down).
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
        val horizontal = Math.sqrt(dx * dx + dz * dz)
        val yaw = Math.toDegrees(Math.atan2(dz, dx)) - 90.0
        val pitch = -Math.toDegrees(Math.atan2(dy, horizontal))
        return doubleArrayOf(yaw, pitch)
    }

    fun lerp(from: Double, to: Double, t: Double): Double = from + (to - from) * t

    /** Smoothstep: glides start and stop without a visible snap at either end. */
    fun ease(t: Double): Double {
        val x = t.coerceIn(0.0, 1.0)
        return x * x * (3.0 - 2.0 * x)
    }
}
