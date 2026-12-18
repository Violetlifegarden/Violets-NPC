package com.huashanlunjian.glbrender.npc.script

import com.huashanlunjian.glbrender.stage.model.StageMath

/**
 * Compatibility facade forwarding to [StageMath].
 * New callers should depend on `com.huashanlunjian.glbrender.stage.model.StageMath` directly.
 */
object GlbCameraMath {
    fun lookAngles(
        fromX: Double,
        fromY: Double,
        fromZ: Double,
        toX: Double,
        toY: Double,
        toZ: Double,
    ): DoubleArray = StageMath.lookAngles(fromX, fromY, fromZ, toX, toY, toZ)

    fun lerp(from: Double, to: Double, t: Double): Double = StageMath.lerp(from, to, t)

    fun ease(t: Double): Double = StageMath.easeSmoothstep(t)
}
