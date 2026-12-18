package com.huashanlunjian.glbrender.render.pose

import top.fifthlight.blazerod.model.animation.AnimationContext
import top.fifthlight.blazerod.model.util.MutableFloat
import top.fifthlight.blazerod.model.util.MutableLong

/**
 * Explicit clip override request (scripted one-shot action, forced clip preview, or scene sync).
 *
 * [epoch] is a monotonic seek counter: when a new epoch is observed, the playback position jumps to
 * [phase] (normalized `0..1`). When [suppressOverlays] is true, upper-body swing and procedural head
 * tracking bow out so the authored clip plays verbatim.
 */
data class ClipOverrideIntent(
    val name: String,
    val loop: LoopMode = LoopMode.LOOP,
    val speed: Float = 1f,
    val phase: Float = 0f,
    val epoch: Int = 0,
    val suppressOverlays: Boolean = true,
)

/**
 * Decoupled diagnostic callback invoked (deduplicated per runtime state) when a forced clip cannot
 * be resolved against the active model asset.
 */
interface PoseDiagnostics {
    fun onMissingClip(requestedName: String, availableNames: List<String>) {}
    fun onModelHasNoClips(requestedName: String, modelId: String) {}

    companion object {
        val NOOP = object : PoseDiagnostics {}
    }
}

/** Pure-value input for evaluating one frame of a [PosePipeline]. */
data class PoseContext(
    val gameTick: Long,
    val partialTick: Float,
    val locomotion: LocomotionSnapshot = LocomotionSnapshot(),
    val headRelativeYawDeg: Float = 0f,
    val headPitchDeg: Float = 0f,
    val swinging: Boolean = false,
    val swingHand: HandSide = HandSide.RIGHT,
    val forcedClip: ClipOverrideIntent? = null,
    val clockPaused: Boolean = false,
    val clockSpeed: Float = 1f,
    /** Optional richer [AnimationContext] (e.g. entity properties); falls back to [ClockAnimationContext]. */
    val animationContext: AnimationContext? = null,
    val diagnostics: PoseDiagnostics = PoseDiagnostics.NOOP,
) {
    fun resolveAnimationContext(): AnimationContext =
        animationContext ?: ClockAnimationContext(gameTick, partialTick)
}

/** Minimal pure-JVM [AnimationContext] carrying only `(gameTick, deltaTick)`. */
class ClockAnimationContext(
    var tick: Long = 0L,
    var delta: Float = 0f,
) : AnimationContext {
    override fun getGameTick(): Long = tick
    override fun getDeltaTick(): Float = delta

    @Suppress("UNCHECKED_CAST")
    override fun <T> getProperty(type: AnimationContext.Property<T>): T? = when (type) {
        AnimationContext.Property.GameTick -> MutableLong(tick) as T
        AnimationContext.Property.DeltaTick -> MutableFloat(delta) as T
        else -> null
    }

    override fun getPropertyTypes(): Set<AnimationContext.Property<*>> = PROPERTIES

    private companion object {
        val PROPERTIES: Set<AnimationContext.Property<*>> = setOf(
            AnimationContext.Property.GameTick,
            AnimationContext.Property.DeltaTick,
        )
    }
}
