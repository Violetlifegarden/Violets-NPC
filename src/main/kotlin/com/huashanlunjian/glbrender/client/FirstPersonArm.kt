package com.huashanlunjian.glbrender.client

import com.huashanlunjian.glbrender.client.npc.anim.GlbNpcAnimator
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f
import top.fifthlight.blazerod.model.HumanoidTag
import top.fifthlight.blazerod.model.TransformId
import top.fifthlight.blazerod.render.api.resource.ModelInstance
import top.fifthlight.blazerod.render.api.resource.RenderScene
import top.fifthlight.blazerod.render.runtime.node.RenderNodeImpl

/**
 * First-person hand. The GLB is one whole-body skinned mesh, so drawing it in the hand slot shows the entire
 * character instead of an arm. Two things turn it into a hand:
 *
 * 1. [mask] collapses every joint outside the arm chain to a single degenerate point. Skinning is a linear blend
 *    of joint matrices, so a vertex with no weight on the chain lands exactly on that point; every triangle made
 *    only of such vertices degenerates and the body disappears while the arm keeps its animated pose. The
 *    collapse lives in [TransformId.EXTERNAL_PARENT_DEFORM], which the clip pipeline never writes, but
 *    `clearTransform()` does clear it - so it is re-applied every frame after the pose is driven.
 * 2. [placement] anchors the hand at a fixed view-space point and rotates the model so the forearm points out
 *    of the bottom-right corner, the way vanilla's arm does. Aiming the forearm instead of using a fixed model
 *    rotation keeps the result independent of the rig's rest pose.
 *
 * Both work off the same arm bones the held-item grip frame uses, so a rig that can hold an item can show a
 * first-person hand.
 */
internal object FirstPersonArm {
    // A zero matrix, not a far-away translation: world = parent * local, and 0 * anything = 0, so every hidden
    // branch and all its descendants land on the exact same point and their triangles degenerate. A translation
    // would be rotated by each branch's own parent, scattering the collapsed geometry into screen-filling slivers.
    private val COLLAPSE = Matrix4f().zero()

    // Where the hand sits in view space, and where the elbow->wrist axis should point. The hand ends up in the
    // lower right and the forearm runs off the bottom-right corner, so the shoulder is never on screen.
    private val anchorX = System.getProperty("glbrender.fp.x", "0.35").toFloat()
    private val anchorY = System.getProperty("glbrender.fp.y", "-0.18").toFloat()
    private val anchorZ = System.getProperty("glbrender.fp.z", "-0.6").toFloat()
    private val scale = System.getProperty("glbrender.fp.scale", "1.0").toFloat()
    private val yaw = Math.toRadians(System.getProperty("glbrender.fp.yaw", "0").toDouble()).toFloat()
    private val pitch = Math.toRadians(System.getProperty("glbrender.fp.pitch", "0").toDouble()).toFloat()
    private val roll = Math.toRadians(System.getProperty("glbrender.fp.roll", "0").toDouble()).toFloat()
    private val TARGET_AIM = Vector3f(-0.5f, 0.6f, -0.62f).normalize()

    private val handMatrix = Matrix4f()
    private val elbowMatrix = Matrix4f()
    private val handPos = Vector3f()
    private val elbowPos = Vector3f()
    private val aim = Vector3f()
    private val targetAim = Vector3f()
    private val rotation = Quaternionf()

    /** Hides everything but the given arm. False when the rig has no resolvable hand bone. */
    fun mask(instance: ModelInstance, scene: RenderScene, left: Boolean): Boolean {
        val handIndex = GlbNpcAnimator.resolveBone(scene, handTag(left)) ?: return false
        val nodes = scene.nodes
        val handNode = nodes[handIndex] as? RenderNodeImpl ?: return false
        val keep = BooleanArray(nodes.size)
        // The chain up to the root has to keep its real transforms or the arm loses its placement.
        var ancestor: RenderNodeImpl? = handNode
        while (ancestor != null) {
            keep[ancestor.nodeIndex] = true
            ancestor = ancestor.parent
        }
        val armIndex = GlbNpcAnimator.resolveBone(scene, upperArmTag(left)) ?: handIndex
        (nodes[armIndex] as? RenderNodeImpl)?.let { keepSubtree(it, keep) }
        for (node in nodes) {
            val impl = node as? RenderNodeImpl ?: continue
            if (keep[impl.nodeIndex]) continue
            // Only the topmost hidden node of a branch needs the collapse; its descendants inherit it.
            val parent = impl.parent
            if (parent != null && !keep[parent.nodeIndex]) continue
            instance.setTransformMatrix(impl.nodeIndex, TransformId.EXTERNAL_PARENT_DEFORM, COLLAPSE)
        }
        return true
    }

    /** View-space placement of the masked model. False when the arm bones cannot be resolved. */
    fun placement(instance: ModelInstance, scene: RenderScene, left: Boolean, out: Matrix4f): Boolean {
        val handIndex = GlbNpcAnimator.resolveBone(scene, handTag(left)) ?: return false
        val elbowIndex = GlbNpcAnimator.resolveBone(scene, lowerArmTag(left)) ?: return false
        instance.copyNodeWorldTransform(handIndex, handMatrix)
        instance.copyNodeWorldTransform(elbowIndex, elbowMatrix)
        handMatrix.getTranslation(handPos)
        elbowMatrix.getTranslation(elbowPos)
        aim.set(handPos).sub(elbowPos)
        if (aim.lengthSquared() < 1e-8f) return false
        aim.normalize()
        // Vanilla mirrors the whole hand slot for the left arm, so it sits in the bottom-left corner instead.
        val sign = if (left) -1f else 1f
        targetAim.set(sign * TARGET_AIM.x, TARGET_AIM.y, TARGET_AIM.z)
        rotation.rotationTo(aim, targetAim)
        out.translation(sign * anchorX, anchorY, anchorZ)
            .rotate(rotation)
            .rotateYXZ(yaw, pitch, roll)
            .translate(-handPos.x, -handPos.y, -handPos.z)
            .scale(scale)
        return true
    }

    private fun keepSubtree(node: RenderNodeImpl, keep: BooleanArray) {
        keep[node.nodeIndex] = true
        for (child in node.children) keepSubtree(child, keep)
    }

    private fun handTag(left: Boolean) = if (left) HumanoidTag.LEFT_HAND else HumanoidTag.RIGHT_HAND
    private fun upperArmTag(left: Boolean) = if (left) HumanoidTag.LEFT_UPPER_ARM else HumanoidTag.RIGHT_UPPER_ARM
    private fun lowerArmTag(left: Boolean) = if (left) HumanoidTag.LEFT_LOWER_ARM else HumanoidTag.RIGHT_LOWER_ARM
}