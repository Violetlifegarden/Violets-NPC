package com.huashanlunjian.glbrender.render.pose

import com.huashanlunjian.glbrender.render.asset.ModelAsset
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f
import top.fifthlight.blazerod.model.HumanoidTag
import top.fifthlight.blazerod.model.TransformId
import top.fifthlight.blazerod.model.animation.AnimationState
import top.fifthlight.blazerod.model.animation.SimpleAnimationState
import top.fifthlight.blazerod.render.api.animation.AnimationItem
import top.fifthlight.blazerod.render.api.animation.AnimationItemInstance
import top.fifthlight.blazerod.render.api.animation.AnimationTransition
import top.fifthlight.blazerod.render.api.animation.AnimationTransitionState
import top.fifthlight.blazerod.render.api.animation.MaskableAnimationItemInstance
import top.fifthlight.blazerod.render.api.resource.ModelInstance
import kotlin.math.PI
import kotlin.math.sin

/**
 * Priority-table base clip selector with forced-clip override, one-shot completion latching,
 * single-clip idle freezing, and critically damped inertialization on clip switches.
 */
class BaseClipPoseLayer(
    private val table: AnimationTable = AnimationTables.DEFAULT_HUMANOID,
    private val inertializationHalfLife: Float = DEFAULT_INERTIALIZATION_HALF_LIFE,
    override val id: String = "base_clip",
    override val priority: Int = PosePipelines.PRIORITY_BASE_CLIP,
) : PoseLayer {

    private class State {
        var baseClip: AnimationItem? = null
        var baseLoop: LoopMode? = null
        var baseItem: AnimationItemInstance? = null
        var baseState: AnimationState? = null
        var baseStateId: String? = null
        var clipEpochSeen: Int = Int.MIN_VALUE
        var clipWarned: String? = null
        var fadeItem: AnimationItemInstance? = null
        var fadeState: AnimationTransitionState? = null
        var suppressedOneShot: String? = null
    }

    override fun apply(
        asset: ModelAsset,
        instance: ModelInstance,
        state: PoseRuntimeState,
        ctx: PoseContext,
        frame: PoseEvalFrame,
    ) {
        val s = state.getOrPut(STATE_KEY) { State() }
        val clips = asset.clips
        val forced = ctx.forcedClip

        if (clips.isEmpty) {
            if (forced != null && forced.name.isNotEmpty()) {
                val warnKey = "${forced.name}|none|${asset.id}"
                if (s.clipWarned != warnKey) {
                    s.clipWarned = warnKey
                    ctx.diagnostics.onModelHasNoClips(forced.name, asset.id)
                }
            }
            return
        }

        val previewClip = forced?.let { clips.findExact(it.name) }
        if (forced != null && forced.name.isNotEmpty() && previewClip == null) {
            val warnKey = "${forced.name}|${clips.size}"
            if (s.clipWarned != warnKey) {
                s.clipWarned = warnKey
                ctx.diagnostics.onMissingClip(forced.name, clips.names)
            }
        }

        latchFinishedOneShot(s)
        val auto = if (previewClip == null) selectState(s, asset, ctx.locomotion) else null

        val clip: AnimationItem
        val loop: LoopMode
        if (previewClip != null) {
            clip = previewClip
            loop = forced.loop
            frame.overlaysSuppressed = forced.suppressOverlays
        } else {
            val chosen = auto ?: return
            clip = chosen.second
            loop = chosen.first.loop
        }

        val animContext = ctx.resolveAnimationContext()
        if (clip !== s.baseClip || loop != s.baseLoop || s.baseState == null) {
            val previousItem = s.baseItem
            val previousState = s.baseState
            instance.clearTransform()
            val itemInstance = AnimationItemInstance.Factory.of(clip)
            val animState = itemInstance.createState(animContext)
            (animState as? SimpleAnimationState)?.let { applyLoopMode(it, loop) }

            s.baseClip = clip
            s.baseLoop = loop
            s.baseItem = itemInstance
            s.baseState = animState
            s.fadeItem = null
            s.fadeState = null
            frame.baseClipSwitched = true

            if (!ctx.clockPaused && previousItem != null && previousState != null && inertializationHalfLife > 0f) {
                AnimationTransition.Factory.createInertialization(
                    source = previousItem,
                    sourceState = previousState,
                    target = itemInstance,
                    targetState = animState,
                    context = animContext,
                    halfLifeSeconds = inertializationHalfLife,
                )?.let { transition ->
                    s.fadeItem = transition.instance
                    s.fadeState = transition.state
                }
            }
        }
        s.baseStateId = if (previewClip == null) auto?.first?.id else null

        val itemInstance = s.baseItem ?: return
        val animState = s.baseState ?: return

        val simpleState = animState as? SimpleAnimationState
        if (simpleState != null) {
            if (previewClip != null) {
                simpleState.paused = ctx.clockPaused
                simpleState.speed = forced.speed * ctx.clockSpeed
                if (s.clipEpochSeen != forced.epoch) {
                    s.clipEpochSeen = forced.epoch
                    simpleState.seek(forced.phase * simpleState.duration)
                }
            } else {
                simpleState.paused = ctx.clockPaused || (clips.size == 1 && auto?.first?.id == "idle")
                simpleState.speed = ctx.clockSpeed
            }
        }

        val fadeItem = s.fadeItem
        val fadeState = s.fadeState
        if (fadeItem != null && fadeState != null) {
            fadeState.updateTime(animContext)
            fadeItem.apply(instance, fadeItem.update(animContext, fadeState))
            if (fadeState.isFinished) {
                s.fadeItem = null
                s.fadeState = null
            }
        } else {
            animState.updateTime(animContext)
            itemInstance.apply(instance, itemInstance.update(animContext, animState))
        }

        frame.baseClipDriven = true
        frame.anyPoseWritten = true
    }

    private fun latchFinishedOneShot(s: State) {
        if (s.fadeState != null) return
        if (s.baseLoop != LoopMode.PLAY_ONCE) return
        val stateId = s.baseStateId ?: return
        val state = s.baseState ?: return
        val duration = state.duration ?: return
        if (duration > 0f && state.getTime() >= duration) {
            s.suppressedOneShot = stateId
        }
    }

    private fun selectState(
        s: State,
        asset: ModelAsset,
        snapshot: LocomotionSnapshot,
    ): Pair<AnimStateRule, AnimationItem>? {
        val raw = table.select(snapshot)
        if (s.suppressedOneShot != null && s.suppressedOneShot != raw?.id) {
            s.suppressedOneShot = null
        }
        val suppressed = s.suppressedOneShot
        val fallbackToFirst = asset.clips.size == 1
        for (rule in table.states) {
            if (rule.id == suppressed) continue
            if (!rule.test(snapshot)) continue
            val clip = if (rule.exactClipNames) {
                rule.clipKeys.firstNotNullOfOrNull(asset.clips::findExact)
            } else {
                asset.clips.findFirstMatching(rule.clipKeys, fallbackToFirst = fallbackToFirst)
            } ?: continue
            return rule to clip
        }
        return null
    }

    private fun applyLoopMode(state: SimpleAnimationState, loop: LoopMode) {
        state.loop = (loop == LoopMode.LOOP)
        state.paused = false
    }

    companion object {
        const val DEFAULT_INERTIALIZATION_HALF_LIFE = 0.12f
        private val STATE_KEY = PoseStateKey<State>("base_clip")
    }
}

/**
 * Procedural humanoid limb-swing / crouch / head-look fallback (replaces `VanillaPlayerPoseDriver`).
 * Activates only when [BaseClipPoseLayer] did not drive any clip, giving clip-less humanoid rigs
 * natural locomotion without stacking on top of baked clips.
 */
class ProceduralHumanoidPoseLayer(
    override val id: String = "procedural_humanoid",
    override val priority: Int = PosePipelines.PRIORITY_PROCEDURAL_FALLBACK,
) : PoseLayer {
    private val scratchQuat = Quaternionf()
    private val scratchVec = Vector3f()

    override fun apply(
        asset: ModelAsset,
        instance: ModelInstance,
        state: PoseRuntimeState,
        ctx: PoseContext,
        frame: PoseEvalFrame,
    ) {
        if (frame.baseClipDriven) return
        val skeleton = asset.skeleton
        val loc = ctx.locomotion
        val speed = loc.limbSwingAmount
        val phase = loc.limbSwing * 0.6662f
        val swingAmp = speed * if (loc.isSprinting) 1.4f else 1.0f
        val crouchAngle = if (loc.isCrouching) 0.5f else 0f

        var wrote = false
        fun setRotX(tag: HumanoidTag, radians: Float) {
            val idx = skeleton.nodeIndexOf(tag) ?: return
            scratchQuat.identity().rotateX(radians)
            instance.setTransformDecomposed(idx, TransformId.RELATIVE_ANIMATION) {
                rotation.set(scratchQuat)
            }
            wrote = true
        }

        val sinPhase = sin(phase)
        setRotX(HumanoidTag.LEFT_UPPER_LEG, sinPhase * swingAmp)
        setRotX(HumanoidTag.RIGHT_UPPER_LEG, -sinPhase * swingAmp)
        setRotX(HumanoidTag.LEFT_LOWER_LEG, sin(phase + 0.3f) * swingAmp * 0.5f + 0.1f)
        setRotX(HumanoidTag.RIGHT_LOWER_LEG, -sin(phase + 0.3f) * swingAmp * 0.5f + 0.1f)

        setRotX(HumanoidTag.LEFT_UPPER_ARM, -sinPhase * swingAmp)
        setRotX(HumanoidTag.RIGHT_UPPER_ARM, sinPhase * swingAmp)
        setRotX(HumanoidTag.LEFT_LOWER_ARM, -sinPhase * swingAmp * 0.3f - 0.1f)
        setRotX(HumanoidTag.RIGHT_LOWER_ARM, sinPhase * swingAmp * 0.3f - 0.1f)

        val bodyTilt = sinPhase * 0.06f * speed + crouchAngle
        setRotX(HumanoidTag.SPINE, bodyTilt)
        setRotX(HumanoidTag.CHEST, crouchAngle * 0.5f)
        setRotX(HumanoidTag.NECK, crouchAngle * 0.2f)

        skeleton.nodeIndexOf(HumanoidTag.HEAD)?.let { headIdx ->
            val headPitch = ctx.headPitchDeg * DEG_TO_RAD + crouchAngle * 0.3f
            val headYaw = wrapDegrees(ctx.headRelativeYawDeg) * DEG_TO_RAD
            scratchQuat.identity().rotateYXZ(headYaw, headPitch, 0f)
            instance.setTransformDecomposed(headIdx, TransformId.RELATIVE_ANIMATION) {
                rotation.set(scratchQuat)
            }
            wrote = true
        }

        skeleton.nodeIndexOf(HumanoidTag.HIPS)?.let { hipsIdx ->
            val hipBob = if (speed > 0.01f) sin(phase * 2f) * 0.02f * speed else 0f
            scratchVec.set(0f, hipBob, 0f)
            instance.setTransformDecomposed(hipsIdx, TransformId.RELATIVE_ANIMATION) {
                translation.set(scratchVec)
            }
            wrote = true
        }

        if (wrote) {
            frame.anyPoseWritten = true
        }
    }
}

/**
 * Masked upper-body swing overlay. Runs when swinging and not suppressed by a forced clip, using
 * [com.huashanlunjian.glbrender.render.asset.RigSkeleton.leftUpperBodyMask] / `rightUpperBodyMask`.
 */
class UpperBodySwingLayer(
    private val clipKeywords: List<String> = DEFAULT_SWING_KEYS,
    override val id: String = "upper_body_swing",
    override val priority: Int = PosePipelines.PRIORITY_UPPER_BODY_OVERLAY,
) : PoseLayer {
    private class State {
        var clip: AnimationItem? = null
        var item: AnimationItemInstance? = null
        var animState: AnimationState? = null
        var hand: HandSide? = null

        fun clear() {
            clip = null
            item = null
            animState = null
            hand = null
        }
    }

    override fun apply(
        asset: ModelAsset,
        instance: ModelInstance,
        state: PoseRuntimeState,
        ctx: PoseContext,
        frame: PoseEvalFrame,
    ) {
        val s = state.getOrPut(STATE_KEY) { State() }
        if (frame.baseClipSwitched) {
            s.clear()
        }
        if (frame.overlaysSuppressed || !ctx.swinging || asset.clips.isEmpty) {
            s.clear()
            return
        }

        val clip = asset.clips.findFirstMatching(clipKeywords, fallbackToFirst = false) ?: return
        val animContext = ctx.resolveAnimationContext()
        if (clip !== s.clip || ctx.swingHand != s.hand || s.animState == null) {
            val itemInstance = AnimationItemInstance.Factory.of(clip)
            val animState = itemInstance.createState(animContext)
            (animState as? SimpleAnimationState)?.let {
                it.loop = false
                it.paused = false
            }
            s.clip = clip
            s.item = itemInstance
            s.animState = animState
            s.hand = ctx.swingHand
        }

        val itemInstance = s.item ?: return
        val animState = s.animState ?: return
        animState.updateTime(animContext)
        val pendingValues = itemInstance.update(animContext, animState)

        val maskable = itemInstance as? MaskableAnimationItemInstance
        if (maskable == null) {
            itemInstance.apply(instance, pendingValues)
        } else {
            val mask = if (ctx.swingHand == HandSide.LEFT) {
                asset.skeleton.leftUpperBodyMask
            } else {
                asset.skeleton.rightUpperBodyMask
            }
            if (mask.any { it }) {
                maskable.applyMasked(instance, pendingValues, mask)
            } else {
                itemInstance.apply(instance, pendingValues)
            }
        }
        frame.anyPoseWritten = true
    }

    companion object {
        val DEFAULT_SWING_KEYS = listOf("swing", "punch", "attack", "hit")
        private val STATE_KEY = PoseStateKey<State>("upper_body_swing")
    }
}

/**
 * Procedural relative head tracking layered on top of a clip-driven base pose in
 * [TransformId.RELATIVE_ANIMATION]. Skipped when suppressed by a forced clip or when procedural
 * fallback already drove the head.
 */
class HeadLookPoseLayer(
    override val id: String = "head_look",
    override val priority: Int = PosePipelines.PRIORITY_HEAD_LOOK,
) : PoseLayer {
    override fun apply(
        asset: ModelAsset,
        instance: ModelInstance,
        state: PoseRuntimeState,
        ctx: PoseContext,
        frame: PoseEvalFrame,
    ) {
        if (!frame.baseClipDriven || frame.overlaysSuppressed) return
        val headIndex = asset.skeleton.nodeIndexOf(HumanoidTag.HEAD) ?: return
        val yawRad = wrapDegrees(ctx.headRelativeYawDeg) * DEG_TO_RAD
        val pitchRad = ctx.headPitchDeg * DEG_TO_RAD
        instance.setTransformDecomposed(headIndex, TransformId.RELATIVE_ANIMATION) {
            rotation.rotationYXZ(yawRad, pitchRad, 0f)
        }
        frame.anyPoseWritten = true
    }
}

/**
 * First-person arm isolation layer (replaces `FirstPersonArm.mask`).
 * Collapses every branch outside the chosen arm chain (and its ancestor chain up to root) via a
 * zero [TransformId.EXTERNAL_PARENT_DEFORM] matrix so skinning degenerates the rest of the body.
 */
class ArmMaskPoseLayer(
    private val hand: HandSide,
    override val id: String = "arm_mask",
    override val priority: Int = PosePipelines.PRIORITY_ARM_MASK,
) : PoseLayer {
    private class CachedMask(
        val hand: HandSide,
        val resolved: Boolean,
        val hiddenRoots: IntArray,
    )

    override fun apply(
        asset: ModelAsset,
        instance: ModelInstance,
        state: PoseRuntimeState,
        ctx: PoseContext,
        frame: PoseEvalFrame,
    ) {
        val cached = state.get(STATE_KEY)?.takeIf { it.hand == hand }
            ?: computeHiddenRoots(asset, hand).also { mask ->
                state.remove(STATE_KEY)
                state.getOrPut(STATE_KEY) { mask }
            }
        if (!cached.resolved) return
        for (nodeIndex in cached.hiddenRoots) {
            instance.setTransformMatrix(nodeIndex, TransformId.EXTERNAL_PARENT_DEFORM, COLLAPSE)
        }
        frame.anyPoseWritten = true
    }

    companion object {
        private val COLLAPSE = Matrix4f().zero()
        private val STATE_KEY = PoseStateKey<CachedMask>("arm_mask")

        /**
         * Stateless one-shot helper for tools (e.g. `OffscreenRender`) that mask a single pose
         * without running a full [PosePipeline]. Returns false when the rig has no resolvable hand.
         */
        fun applyOnce(asset: ModelAsset, instance: ModelInstance, hand: HandSide): Boolean {
            val mask = computeHiddenRoots(asset, hand)
            if (!mask.resolved) return false
            for (nodeIndex in mask.hiddenRoots) {
                instance.setTransformMatrix(nodeIndex, TransformId.EXTERNAL_PARENT_DEFORM, COLLAPSE)
            }
            return true
        }

        fun canMask(asset: ModelAsset, hand: HandSide): Boolean =
            asset.skeleton.nodeIndexOf(handTag(hand)) != null

        private fun computeHiddenRoots(asset: ModelAsset, hand: HandSide): CachedMask {
            val skeleton = asset.skeleton
            val handIndex = skeleton.nodeIndexOf(handTag(hand))
                ?: return CachedMask(hand, false, IntArray(0))
            val armIndex = skeleton.nodeIndexOf(upperArmTag(hand)) ?: handIndex
            val keep = skeleton.buildBranchMask(
                rootNodeIndex = armIndex,
                keepAncestorsOfNodeIndex = handIndex,
            )
            val roots = ArrayList<Int>()
            for (node in asset.scene.nodes) {
                if (keep[node.nodeIndex]) continue
                val parent = node.parent
                if (parent != null && !keep[parent.nodeIndex]) continue
                roots.add(node.nodeIndex)
            }
            return CachedMask(hand, true, roots.toIntArray())
        }

        private fun handTag(hand: HandSide) =
            if (hand == HandSide.LEFT) HumanoidTag.LEFT_HAND else HumanoidTag.RIGHT_HAND

        private fun upperArmTag(hand: HandSide) =
            if (hand == HandSide.LEFT) HumanoidTag.LEFT_UPPER_ARM else HumanoidTag.RIGHT_UPPER_ARM
    }
}

private const val DEG_TO_RAD = (PI / 180.0).toFloat()

private fun wrapDegrees(degrees: Float): Float {
    var d = degrees % 360f
    if (d >= 180f) d -= 360f
    if (d < -180f) d += 360f
    return d
}
