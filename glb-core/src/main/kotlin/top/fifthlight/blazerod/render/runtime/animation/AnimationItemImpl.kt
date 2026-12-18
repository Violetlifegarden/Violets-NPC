package top.fifthlight.blazerod.render.runtime.animation

import top.fifthlight.blazerod.model.Scene
import top.fifthlight.blazerod.model.animation.Animation
import top.fifthlight.blazerod.model.animation.AnimationContext
import top.fifthlight.blazerod.model.animation.AnimationState
import top.fifthlight.blazerod.render.api.animation.AnimationItem
import top.fifthlight.blazerod.render.api.animation.AnimationItemInstance
import top.fifthlight.blazerod.render.api.animation.AnimationItemPendingValues
import top.fifthlight.blazerod.render.api.animation.MaskableAnimationItemInstance
import top.fifthlight.blazerod.render.api.resource.ModelInstance
import top.fifthlight.blazerod.render.api.resource.RenderScene
import top.fifthlight.blazerod.render.runtime.ModelInstanceImpl
import top.fifthlight.blazerod.render.runtime.RenderSceneImpl
import java.util.concurrent.ConcurrentLinkedDeque

class AnimationItemImpl(
    override val name: String? = null,
    val animation: Animation,
    val channels: List<AnimationChannelItem<*, *, *>>,
    internal val retarget: RetargetPlan? = null,
) : AnimationItem {
    override val duration
        get() = animation.duration

    override val channelCount: Int
        get() = channels.size

    override val isRetargeted: Boolean
        get() = retarget != null

    fun createState(context: AnimationContext) = animation.createState(context)

    companion object {
        @JvmStatic
        fun load(
            scene: RenderScene,
            animation: Animation,
            retargetSource: Scene? = null,
        ) = AnimationLoader.load(scene as RenderSceneImpl, animation, retargetSource)
    }
}

class AnimationItemPendingValuesImpl(animationItem: AnimationItemImpl) : AnimationItemPendingValues {
    @Volatile
    var applied: Boolean = false

    val pendingValues = Array(animationItem.channels.size) { animationItem.channels[it].createPendingValue() }
}

class AnimationItemInstanceImpl(val animationItem: AnimationItemImpl) : AnimationItemInstance,
    MaskableAnimationItemInstance {
    constructor(animationItem: AnimationItem) : this(animationItem as AnimationItemImpl)

    private val pendingStack = ConcurrentLinkedDeque<AnimationItemPendingValuesImpl>()

    private val retargetScratch = animationItem.retarget?.createScratch()

    override fun createState(context: AnimationContext) = animationItem.createState(context)

    @Suppress("UNCHECKED_CAST", "NOTHING_TO_INLINE")
    private inline fun <P : Any> AnimationChannelItem<*, *, P>.updateUnsafe(
        context: AnimationContext,
        state: AnimationState,
        pendingValue: Any,
    ) = update(context, state, pendingValue as P)

    @Suppress("UNCHECKED_CAST", "NOTHING_TO_INLINE")
    private inline fun <P : Any> AnimationChannelItem<*, *, P>.applyUnsafe(
        instance: ModelInstanceImpl,
        pendingValue: Any,
    ) = apply(instance, pendingValue as P)

    override fun update(context: AnimationContext, state: AnimationState) =
        (pendingStack.pollLast() ?: AnimationItemPendingValuesImpl(animationItem)).also {
            it.applied = false
            animationItem.channels.forEachIndexed { index, channel ->
                channel.updateUnsafe(context, state, it.pendingValues[index])
            }
            // Retargeted clips solve their locals after sampling, so every consumer (apply, masked apply and the
            // inertializer's pose capture) keeps seeing plain target-rig channel values.
            animationItem.retarget?.solve(it.pendingValues, retargetScratch!!)
        }

    override fun apply(instance: ModelInstance, pendingValues: AnimationItemPendingValues) {
        val instance = instance as ModelInstanceImpl
        val pendingValues = pendingValues as AnimationItemPendingValuesImpl
        animationItem.channels.forEachIndexed { index, channel ->
            pendingValues.pendingValues[index].let { pendingValue ->
                channel.applyUnsafe(instance, pendingValue)
            }
        }
        if (!pendingValues.applied) {
            pendingValues.applied = true
            pendingStack.addLast(pendingValues)
        }
    }

    override fun applyMasked(
        instance: ModelInstance,
        pendingValues: AnimationItemPendingValues,
        allowedNodeIndices: BooleanArray,
    ) {
        val instance = instance as ModelInstanceImpl
        val pendingValues = pendingValues as AnimationItemPendingValuesImpl

        animationItem.channels.forEachIndexed { index, channel ->
            val targetNodeIndex = channel.targetNodeIndex
            if (targetNodeIndex == null || targetNodeIndex !in allowedNodeIndices.indices || !allowedNodeIndices[targetNodeIndex]) {
                return@forEachIndexed
            }

            pendingValues.pendingValues[index].let { pendingValue ->
                channel.applyUnsafe(instance, pendingValue)
            }
        }
        if (!pendingValues.applied) {
            pendingValues.applied = true
            pendingStack.addLast(pendingValues)
        }
    }
}
