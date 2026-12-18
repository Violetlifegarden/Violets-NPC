package top.fifthlight.blazerod.render.api.animation

import top.fifthlight.blazerod.model.Scene
import top.fifthlight.blazerod.model.animation.Animation
import top.fifthlight.blazerod.model.animation.AnimationContext
import top.fifthlight.blazerod.model.animation.AnimationState
import top.fifthlight.blazerod.render.api.resource.ModelInstance
import top.fifthlight.blazerod.render.api.resource.RenderScene

interface AnimationItem {
    val name: String?
    val duration: Float?
    val channelCount: Int
    val isRetargeted: Boolean
        get() = false
    val isEmpty: Boolean
        get() = channelCount == 0

    interface Factory {
        fun load(scene: RenderScene, animation: Animation): AnimationItem

        /**
         * Binds [animation] onto [scene]. When [sourceScene] is provided and the animation was
         * authored on a different rig, its channels are retargeted into [scene]'s rest frame.
         */
        fun bind(scene: RenderScene, animation: Animation, sourceScene: Scene? = null): AnimationItem

        companion object : Factory {
            var impl: Factory? = null

            private fun requireImpl() = requireNotNull(impl) { "AnimationItem.Factory has no implementation" }

            override fun load(scene: RenderScene, animation: Animation): AnimationItem =
                requireImpl().load(scene, animation)

            override fun bind(scene: RenderScene, animation: Animation, sourceScene: Scene?): AnimationItem =
                requireImpl().bind(scene, animation, sourceScene)
        }
    }
}

interface AnimationItemPendingValues

interface AnimationItemInstance {
    fun createState(context: AnimationContext): AnimationState
    fun update(context: AnimationContext, state: AnimationState): AnimationItemPendingValues
    fun apply(instance: ModelInstance, pendingValues: AnimationItemPendingValues)

    interface Factory {
        fun of(animation: AnimationItem): AnimationItemInstance

        companion object : Factory {
            var impl: Factory? = null

            override fun of(animation: AnimationItem): AnimationItemInstance =
                requireNotNull(impl) { "AnimationItemInstance.Factory has no implementation" }.of(animation)
        }
    }
}

interface MaskableAnimationItemInstance {
    fun applyMasked(
        instance: ModelInstance,
        pendingValues: AnimationItemPendingValues,
        allowedNodeIndices: BooleanArray,
    )
}
