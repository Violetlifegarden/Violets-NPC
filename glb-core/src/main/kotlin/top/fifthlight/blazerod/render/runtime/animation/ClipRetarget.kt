package top.fifthlight.blazerod.render.runtime.animation

import top.fifthlight.blazerod.model.Scene
import top.fifthlight.blazerod.model.animation.Animation
import top.fifthlight.blazerod.model.animation.AnimationChannel
import top.fifthlight.blazerod.model.animation.AnimationContext
import top.fifthlight.blazerod.model.animation.AnimationState
import top.fifthlight.blazerod.render.api.resource.RenderScene

/**
 * Binds a glTF clip to a rig, re-expressing its rotations in that rig's rest frame.
 *
 * glTF rotation channels store each bone's absolute local rotation, so a clip baked on another skeleton applied
 * as-is layers that skeleton's rest pose under this one. Rotations are therefore retargeted, not copied:
 * [RetargetPlan] re-aims each driven bone at the direction the source clip gives it while keeping this rig's own
 * rest roll, so a rig with a different rest pose (T-pose against A-pose) and different bone rolls still moves its
 * limbs the way the clip does. Undriven bones between two driven joints are compensated through the target's own
 * hierarchy.
 *
 * Channels bind by node id, then node name, then humanoid tag (same order as [AnimationLoader]), which is how a rig
 * carrying the standard Mixamo names plays clips baked on another Mixamo rig. Translation channels are retargeted
 * too: their displacement is carried into the target's units and parent space, because a fall authored on the
 * library rig has to bring a shorter rig down to its own floor, not stay at library hip height.
 */
object ClipRetarget {
    fun bind(scene: RenderScene, animation: Animation, sourceScene: Scene): AnimationItemImpl {
        if (authoredOn(scene, animation)) {
            return AnimationItemImpl.load(scene, animation)
        }
        val retargeted = animation.channels.filter {
            it.type == AnimationChannel.Type.Rotation || it.type == AnimationChannel.Type.Translation
        }
        return AnimationItemImpl.load(scene, RetargetedChannels(animation, retargeted), sourceScene)
    }

    private fun authoredOn(scene: RenderScene, animation: Animation) = animation.channels.any { channel ->
        val node = (channel.typeData as? AnimationChannel.Type.TransformData)?.node ?: return@any false
        node.targetNode?.id?.let { scene.nodeIdMap.containsKey(it) } == true
    }

    private class RetargetedChannels(
        private val original: Animation,
        override val channels: List<AnimationChannel<*, *>>,
    ) : Animation {
        override val name: String? get() = original.name
        override val duration: Float? get() = original.duration
        override fun createState(context: AnimationContext): AnimationState = original.createState(context)
    }
}
