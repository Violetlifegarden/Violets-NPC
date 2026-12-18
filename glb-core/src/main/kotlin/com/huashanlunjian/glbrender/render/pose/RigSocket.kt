package com.huashanlunjian.glbrender.render.pose

import com.huashanlunjian.glbrender.render.asset.ModelAsset
import org.joml.Matrix3f
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f
import top.fifthlight.blazerod.model.HumanoidTag
import top.fifthlight.blazerod.render.api.resource.ModelInstance
import kotlin.math.cos
import kotlin.math.sin

/** Named attachment point resolved against a posed [ModelInstance] after `updateRenderData`. */
sealed interface RigSocket {
    /** Right-hand item grip frame (anatomical arm-plane frame with legacy hand-bone fallback). */
    data object RightHandGrip : RigSocket

    /** Left-hand item grip frame (mirrored anatomical frame with legacy hand-bone fallback). */
    data object LeftHandGrip : RigSocket

    /** Model-space transform of a resolved humanoid bone. */
    data class HumanoidBone(val tag: HumanoidTag) : RigSocket

    /** Model-space transform of an arbitrary named node. */
    data class NamedNode(val name: String) : RigSocket
}

/** Solved model-space socket position and orientation (scale intentionally omitted). */
data class SocketTransform(
    val position: Vector3f = Vector3f(),
    val rotation: Quaternionf = Quaternionf(),
)

/**
 * Resolves [RigSocket] transforms on a posed [ModelInstance].
 * Must be called after [PosePipeline.evaluate] (or `instance.updateRenderData`).
 */
interface RigSocketResolver {
    fun resolve(
        asset: ModelAsset,
        instance: ModelInstance,
        socket: RigSocket,
        out: SocketTransform,
    ): Boolean
}

/**
 * Default [RigSocketResolver] with instance-owned scratch buffers (no shared mutable static matrices).
 * Absorbs `HeldItemFrame`'s anatomical grip solver plus generic humanoid/named-node socket reads.
 */
class DefaultRigSocketResolver : RigSocketResolver {
    private val handMatrix = Matrix4f()
    private val elbowMatrix = Matrix4f()
    private val rightShoulderMatrix = Matrix4f()
    private val leftShoulderMatrix = Matrix4f()
    private val handPos = Vector3f()
    private val elbowPos = Vector3f()
    private val rightShoulderPos = Vector3f()
    private val leftShoulderPos = Vector3f()
    private val armAxis = Vector3f()
    private val sideAxis = Vector3f()
    private val normalAxis = Vector3f()
    private val basisX = Vector3f()
    private val basisY = Vector3f()
    private val basisZ = Vector3f()
    private val basis = Matrix3f()

    override fun resolve(
        asset: ModelAsset,
        instance: ModelInstance,
        socket: RigSocket,
        out: SocketTransform,
    ): Boolean = when (socket) {
        RigSocket.RightHandGrip -> resolveHandGrip(asset, instance, left = false, out)
        RigSocket.LeftHandGrip -> resolveHandGrip(asset, instance, left = true, out)
        is RigSocket.HumanoidBone -> {
            val nodeIndex = asset.skeleton.nodeIndexOf(socket.tag) ?: return false
            resolveNode(instance, nodeIndex, out)
        }
        is RigSocket.NamedNode -> {
            val nodeIndex = asset.skeleton.nodeIndexOf(socket.name) ?: return false
            resolveNode(instance, nodeIndex, out)
        }
    }

    private fun resolveHandGrip(
        asset: ModelAsset,
        instance: ModelInstance,
        left: Boolean,
        out: SocketTransform,
    ): Boolean {
        val skeleton = asset.skeleton
        val handTag = if (left) HumanoidTag.LEFT_HAND else HumanoidTag.RIGHT_HAND
        val handNode = skeleton.nodeIndexOf(handTag) ?: return false

        val elbowNode = skeleton.nodeIndexOf(if (left) HumanoidTag.LEFT_LOWER_ARM else HumanoidTag.RIGHT_LOWER_ARM)
        val leftShoulderNode = skeleton.nodeIndexOf(HumanoidTag.LEFT_UPPER_ARM)
        val rightShoulderNode = skeleton.nodeIndexOf(HumanoidTag.RIGHT_UPPER_ARM)

        if (elbowNode != null && leftShoulderNode != null && rightShoulderNode != null) {
            if (computeAnatomicalGrip(instance, handNode, elbowNode, leftShoulderNode, rightShoulderNode, left, out)) {
                return true
            }
        }
        // Fallback for arm-less rigs: hand bone transform plus legacy ArmorStand correction.
        instance.copyNodeWorldTransform(handNode, handMatrix)
        handMatrix.getTranslation(out.position)
        handMatrix.getUnnormalizedRotation(out.rotation).normalize()
        out.rotation.mul(LEGACY_HAND_CORRECTION)
        return true
    }

    private fun computeAnatomicalGrip(
        instance: ModelInstance,
        handNode: Int,
        elbowNode: Int,
        leftShoulderNode: Int,
        rightShoulderNode: Int,
        left: Boolean,
        out: SocketTransform,
    ): Boolean {
        instance.copyNodeWorldTransform(handNode, handMatrix)
        handMatrix.getTranslation(handPos)
        instance.copyNodeWorldTransform(elbowNode, elbowMatrix)
        elbowMatrix.getTranslation(elbowPos)
        instance.copyNodeWorldTransform(rightShoulderNode, rightShoulderMatrix)
        rightShoulderMatrix.getTranslation(rightShoulderPos)
        instance.copyNodeWorldTransform(leftShoulderNode, leftShoulderMatrix)
        leftShoulderMatrix.getTranslation(leftShoulderPos)

        armAxis.set(handPos).sub(elbowPos)
        if (armAxis.lengthSquared() < DEGENERATE_SQUARED) return false
        armAxis.normalize()

        sideAxis.set(rightShoulderPos).sub(leftShoulderPos)
        if (sideAxis.lengthSquared() < DEGENERATE_SQUARED) return false
        sideAxis.normalize()

        normalAxis.set(armAxis).cross(sideAxis)
        if (normalAxis.lengthSquared() < DEGENERATE_SQUARED) {
            normalAxis.set(armAxis).cross(0f, 1f, 0f)
            if (normalAxis.lengthSquared() < DEGENERATE_SQUARED) return false
        }
        normalAxis.normalize()
        sideAxis.set(normalAxis).cross(armAxis).normalize()

        val sign = if (left) -1f else 1f
        basisX.set(sideAxis).mul(-sign * SIN_TWIST).fma(COS_TWIST, normalAxis)
        basisY.set(sideAxis).mul(sign * COS_TWIST).fma(SIN_TWIST, normalAxis)
        basisZ.set(armAxis).negate()
        basis.set(
            basisX.x, basisY.x, basisZ.x,
            basisX.y, basisY.y, basisZ.y,
            basisX.z, basisY.z, basisZ.z,
        )
        out.rotation.setFromUnnormalized(basis).normalize()
        out.position.set(handPos)
        return true
    }

    private fun resolveNode(instance: ModelInstance, nodeIndex: Int, out: SocketTransform): Boolean {
        instance.copyNodeWorldTransform(nodeIndex, handMatrix)
        handMatrix.getTranslation(out.position)
        handMatrix.getUnnormalizedRotation(out.rotation).normalize()
        return true
    }

    companion object {
        /** Uniform item scale matching vanilla held items at GLB-hand proportions. */
        const val HAND_ITEM_SCALE = 0.9f

        private const val GRIP_TWIST_DEGREES = 15.0
        private const val DEGENERATE_SQUARED = 1e-8f
        private val COS_TWIST = cos(Math.toRadians(GRIP_TWIST_DEGREES)).toFloat()
        private val SIN_TWIST = sin(Math.toRadians(GRIP_TWIST_DEGREES)).toFloat()
        private val LEGACY_HAND_CORRECTION = Quaternionf()
            .rotationX(Math.toRadians(-90.0).toFloat())
            .rotateY(Math.toRadians(180.0).toFloat())
    }
}

/** View-space framing knobs for first-person arm placement (pure value, decoupled from JVM props). */
data class FirstPersonArmConfig(
    val anchorX: Float = 0.35f,
    val anchorY: Float = -0.18f,
    val anchorZ: Float = -0.6f,
    val scale: Float = 1.0f,
    val yawDeg: Float = 0f,
    val pitchDeg: Float = 0f,
    val rollDeg: Float = 0f,
)

/**
 * Computes the view-space placement matrix anchoring a masked character arm into the first-person
 * hand slot (replaces `FirstPersonArm.placement`).
 */
object FirstPersonArmPlacement {
    private val TARGET_AIM = Vector3f(-0.5f, 0.6f, -0.62f).normalize()

    fun compute(
        asset: ModelAsset,
        instance: ModelInstance,
        hand: HandSide,
        config: FirstPersonArmConfig = FirstPersonArmConfig(),
        out: Matrix4f,
    ): Boolean {
        val left = hand == HandSide.LEFT
        val skeleton = asset.skeleton
        val handIndex = skeleton.nodeIndexOf(if (left) HumanoidTag.LEFT_HAND else HumanoidTag.RIGHT_HAND)
            ?: return false
        val elbowIndex = skeleton.nodeIndexOf(if (left) HumanoidTag.LEFT_LOWER_ARM else HumanoidTag.RIGHT_LOWER_ARM)
            ?: return false

        val handMatrix = Matrix4f()
        val elbowMatrix = Matrix4f()
        instance.copyNodeWorldTransform(handIndex, handMatrix)
        instance.copyNodeWorldTransform(elbowIndex, elbowMatrix)

        val handPos = handMatrix.getTranslation(Vector3f())
        val elbowPos = elbowMatrix.getTranslation(Vector3f())
        val aim = Vector3f(handPos).sub(elbowPos)
        if (aim.lengthSquared() < 1e-8f) return false
        aim.normalize()

        val sign = if (left) -1f else 1f
        val targetAim = Vector3f(sign * TARGET_AIM.x, TARGET_AIM.y, TARGET_AIM.z)
        val rotation = Quaternionf().rotationTo(aim, targetAim)
        val yawRad = Math.toRadians(config.yawDeg.toDouble()).toFloat()
        val pitchRad = Math.toRadians(config.pitchDeg.toDouble()).toFloat()
        val rollRad = Math.toRadians(config.rollDeg.toDouble()).toFloat()

        out.translation(sign * config.anchorX, config.anchorY, config.anchorZ)
            .rotate(rotation)
            .rotateYXZ(yawRad, pitchRad, rollRad)
            .translate(-handPos.x, -handPos.y, -handPos.z)
            .scale(config.scale)
        return true
    }
}
