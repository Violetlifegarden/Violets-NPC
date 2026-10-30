package com.huashanlunjian.glbrender.client

import com.huashanlunjian.glbrender.client.npc.anim.GlbNpcAnimator
import org.joml.Matrix3f
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f
import top.fifthlight.blazerod.model.HumanoidTag
import top.fifthlight.blazerod.render.api.resource.ModelInstance
import top.fifthlight.blazerod.render.api.resource.RenderScene

/**
 * Grip frame for a held item, built from the arm's anatomy instead of from the hand bone's own axes.
 *
 * A hand bone's local axes carry its rig's rest roll, which has nothing to do with where the palm faces:
 * the Mixamo-sourced arms.glb and the renamed MMD rig deepseek-chan.glb differ by >100° in hand rest
 * orientation, so a fixed correction layered on top of the bone rotation (the old -90X/180Y pair) points
 * the sword backwards on one of them. Vanilla has no wrist joint at all -- its held item follows the arm --
 * so this frame is built from aim directions, which the clip retarget transfers exactly:
 *
 *  - [e1] = wrist - elbow, the forearm axis (points down when the arm hangs)
 *  - [side] = right arm minus left arm, the shoulder line (points to the character's right)
 *  - [normal] = e1 x side, the arm-plane normal, and side is re-orthogonalised against e1
 *
 * The item axes are fixed in that frame and mirrored for the left hand: the blade lies along the shoulder
 * line, the flat faces the arm-plane normal, and the item's local +Z points back up the arm. The 15° twist
 * is the value fitted from arms.glb's idle pose, i.e. it reproduces the look the old fixed correction gave
 * on that rig while giving every other rig the same grip.
 */
internal object HeldItemFrame {
    /** Uniform item scale; a vanilla item at GLB-hand proportions. */
    const val SCALE = 0.9f

    /** Twist about the forearm axis; fitted from arms.glb (see the class comment). */
    private const val GRIP_TWIST_DEGREES = 15.0f

    /** Correction the old code applied on the hand bone, kept for rigs without arm bones. */
    private val LEGACY_CORRECTION = Quaternionf()
        .rotationX(Math.toRadians(-90.0).toFloat())
        .rotateY(Math.toRadians(180.0).toFloat())

    private val handMatrix = Matrix4f()
    private val elbowMatrix = Matrix4f()
    private val shoulderMatrix = Matrix4f()
    private val otherShoulderMatrix = Matrix4f()
    private val handPos = Vector3f()
    private val elbowPos = Vector3f()
    private val shoulderPos = Vector3f()
    private val otherShoulderPos = Vector3f()
    private val armAxis = Vector3f()
    private val sideAxis = Vector3f()
    private val normalAxis = Vector3f()
    private val basis = Matrix3f()

    private val COS_TWIST = Math.cos(Math.toRadians(GRIP_TWIST_DEGREES.toDouble())).toFloat()
    private val SIN_TWIST = Math.sin(Math.toRadians(GRIP_TWIST_DEGREES.toDouble())).toFloat()

    /**
     * Writes the hand's scene-space origin into [outPosition] and the grip frame into [outRotation].
     *
     * Returns false when the rig has no resolvable arm bones (no humanoid tags and no recognised bone
     * names), in which case the caller falls back to the hand bone plus [LEGACY_CORRECTION].
     */
    fun compute(
        instance: ModelInstance,
        scene: RenderScene,
        tag: HumanoidTag,
        outPosition: Vector3f,
        outRotation: Quaternionf,
    ): Boolean {
        val left = tag == HumanoidTag.LEFT_HAND
        val handNode = GlbNpcAnimator.resolveBone(scene, tag) ?: return false
        val elbowNode = GlbNpcAnimator.resolveBone(
            scene, if (left) HumanoidTag.LEFT_LOWER_ARM else HumanoidTag.RIGHT_LOWER_ARM,
        ) ?: return false
        val shoulderNode = GlbNpcAnimator.resolveBone(
            scene, if (left) HumanoidTag.LEFT_UPPER_ARM else HumanoidTag.RIGHT_UPPER_ARM,
        ) ?: return false
        val leftShoulderNode = GlbNpcAnimator.resolveBone(scene, HumanoidTag.LEFT_UPPER_ARM) ?: return false
        val rightShoulderNode = GlbNpcAnimator.resolveBone(scene, HumanoidTag.RIGHT_UPPER_ARM) ?: return false

        instance.copyNodeWorldTransform(handNode, handMatrix)
        handMatrix.getTranslation(handPos)
        instance.copyNodeWorldTransform(elbowNode, elbowMatrix)
        elbowMatrix.getTranslation(elbowPos)
        instance.copyNodeWorldTransform(rightShoulderNode, shoulderMatrix)
        shoulderMatrix.getTranslation(shoulderPos)
        instance.copyNodeWorldTransform(leftShoulderNode, otherShoulderMatrix)
        otherShoulderMatrix.getTranslation(otherShoulderPos)

        armAxis.set(handPos).sub(elbowPos)
        if (armAxis.lengthSquared() < DEGENERATE_SQUARED) return false
        armAxis.normalize()

        sideAxis.set(shoulderPos).sub(otherShoulderPos)
        if (sideAxis.lengthSquared() < DEGENERATE_SQUARED) return false
        sideAxis.normalize()

        // A T-pose puts the arm along the shoulder line, which leaves the arm plane undefined; fall back to
        // world up (the bind pose is vertical in practice) and give up if that is degenerate too.
        normalAxis.set(armAxis).cross(sideAxis)
        if (normalAxis.lengthSquared() < DEGENERATE_SQUARED) {
            normalAxis.set(armAxis).cross(0f, 1f, 0f)
            if (normalAxis.lengthSquared() < DEGENERATE_SQUARED) return false
        }
        normalAxis.normalize()
        sideAxis.set(normalAxis).cross(armAxis).normalize()

        // Columns are the item's local X (flat), Y (blade) and Z (back up the arm), mirrored for the left hand.
        val sign = if (left) -1f else 1f
        val x = Vector3f(sideAxis).mul(-sign * SIN_TWIST).fma(COS_TWIST, normalAxis)
        val y = Vector3f(sideAxis).mul(sign * COS_TWIST).fma(SIN_TWIST, normalAxis)
        val z = Vector3f(armAxis).negate()
        basis.set(
            x.x, y.x, z.x,
            x.y, y.y, z.y,
            x.z, y.z, z.z,
        )
        outRotation.setFromUnnormalized(basis)
        outPosition.set(handPos)
        return true
    }

    /** Legacy placement for rigs without arm bones: hand bone rotation plus the old fixed correction. */
    fun legacy(
        instance: ModelInstance,
        scene: RenderScene,
        tag: HumanoidTag,
        outPosition: Vector3f,
        outRotation: Quaternionf,
    ): Boolean {
        val nodeIndex = GlbNpcAnimator.resolveBone(scene, tag) ?: return false
        instance.copyNodeWorldTransform(nodeIndex, handMatrix)
        handMatrix.getTranslation(outPosition)
        handMatrix.getUnnormalizedRotation(outRotation).normalize()
        outRotation.mul(LEGACY_CORRECTION)
        return true
    }

    private const val DEGENERATE_SQUARED = 1e-8f
}
