package top.fifthlight.blazerod.render.api.animation

import top.fifthlight.blazerod.model.animation.AnimationContext
import top.fifthlight.blazerod.model.animation.AnimationState

/**
 * Runtime state for a transition between two animations (e.g. inertialization).
 * Exposes completion without leaking the concrete transition implementation to callers.
 */
interface AnimationTransitionState : AnimationState {
    val elapsedTime: Float
    val isFinished: Boolean
        get() = elapsedTime >= (duration ?: 0f)
}

/** Paired transition evaluator and its live state. */
data class AnimationTransitionHandle(
    val instance: AnimationItemInstance,
    val state: AnimationTransitionState,
)

/**
 * Factory entry point for pose transitions (such as critically damped inertialization),
 * keeping callers decoupled from `render.runtime.animation`.
 */
object AnimationTransition {
    interface Factory {
        /**
         * Creates an inertialization transition carrying the outgoing pose from [source]/[sourceState]
         * into [target]/[targetState]. Returns null if either instance does not support inertialization.
         */
        fun createInertialization(
            source: AnimationItemInstance,
            sourceState: AnimationState,
            target: AnimationItemInstance,
            targetState: AnimationState,
            context: AnimationContext,
            halfLifeSeconds: Float,
        ): AnimationTransitionHandle?

        companion object : Factory {
            var impl: Factory? = null

            override fun createInertialization(
                source: AnimationItemInstance,
                sourceState: AnimationState,
                target: AnimationItemInstance,
                targetState: AnimationState,
                context: AnimationContext,
                halfLifeSeconds: Float,
            ): AnimationTransitionHandle? =
                requireNotNull(impl) { "AnimationTransition.Factory has no implementation" }
                    .createInertialization(source, sourceState, target, targetState, context, halfLifeSeconds)
        }
    }
}
