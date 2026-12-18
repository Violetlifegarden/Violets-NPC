package com.huashanlunjian.glbrender.render.pose

import com.huashanlunjian.glbrender.render.asset.ModelAsset
import top.fifthlight.blazerod.render.api.resource.ModelInstance

/** Type-safe key for per-layer state stored inside [PoseRuntimeState]. */
class PoseStateKey<T : Any>(val name: String) {
    override fun toString(): String = "PoseStateKey($name)"
}

/**
 * Extensible per-host runtime container for [PoseLayer] state.
 *
 * Each layer stores its private state under a [PoseStateKey]; adding future layers (expressions,
 * spring bones, script bone overrides) requires zero edits to this class. Switching models or
 * reloading an asset automatically clears all stored layer states.
 */
class PoseRuntimeState {
    private val slots = HashMap<PoseStateKey<*>, Any>()
    private var boundAsset: ModelAsset? = null
    private var boundGeneration: Long = -1L

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> getOrPut(key: PoseStateKey<T>, factory: () -> T): T =
        slots.getOrPut(key, factory) as T

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> get(key: PoseStateKey<T>): T? = slots[key] as? T

    fun remove(key: PoseStateKey<*>) {
        slots.remove(key)
    }

    fun reset() {
        slots.clear()
        boundAsset = null
        boundGeneration = -1L
    }

    internal fun syncAsset(asset: ModelAsset) {
        if (boundAsset !== asset || boundGeneration != asset.generation) {
            slots.clear()
            boundAsset = asset
            boundGeneration = asset.generation
        }
    }
}

/** Mutable per-frame communication scratchpad shared across layers during [PosePipeline.evaluate]. */
class PoseEvalFrame {
    /** True when the base clip layer drove bone transforms this frame. */
    var baseClipDriven: Boolean = false

    /** True when the base clip switched on this frame (signals overlay layers to drop stale state). */
    var baseClipSwitched: Boolean = false

    /** True when an active forced clip requests suppressing upper-body swing and head tracking. */
    var overlaysSuppressed: Boolean = false

    /** True when any layer wrote bone transforms. */
    var anyPoseWritten: Boolean = false

    internal fun reset() {
        baseClipDriven = false
        baseClipSwitched = false
        overlaysSuppressed = false
        anyPoseWritten = false
    }
}

/** Read-only summary returned by [PosePipeline.evaluate]. */
data class PoseEvalResult(
    val baseClipDriven: Boolean,
    val overlaysSuppressed: Boolean,
    val anyPoseWritten: Boolean,
)

/**
 * Pluggable pose stage executed by [PosePipeline] in ascending [priority] order.
 * Layers write bone transforms to [ModelInstance] (`TransformId.*`) before `updateRenderData`.
 */
interface PoseLayer {
    val id: String
    val priority: Int

    fun apply(
        asset: ModelAsset,
        instance: ModelInstance,
        state: PoseRuntimeState,
        ctx: PoseContext,
        frame: PoseEvalFrame,
    )
}

/**
 * Composable pose evaluation pipeline.
 * Runs all registered [PoseLayer]s in priority order and finishes with `instance.updateRenderData(partialTick)`.
 */
class PosePipeline(layers: List<PoseLayer>) {
    val layers: List<PoseLayer> = layers.sortedBy { it.priority }

    private val evalFrame = PoseEvalFrame()

    /** Returns a new pipeline with [layer] added (or replacing an existing layer with the same [PoseLayer.id]). */
    fun withLayer(layer: PoseLayer): PosePipeline =
        PosePipeline(layers.filterNot { it.id == layer.id } + layer)

    /** Returns a new pipeline without the layer whose id equals [layerId]. */
    fun withoutLayer(layerId: String): PosePipeline =
        PosePipeline(layers.filterNot { it.id == layerId })

    fun evaluate(
        asset: ModelAsset,
        instance: ModelInstance,
        state: PoseRuntimeState,
        ctx: PoseContext,
    ): PoseEvalResult {
        state.syncAsset(asset)
        evalFrame.reset()
        for (layer in layers) {
            layer.apply(asset, instance, state, ctx, evalFrame)
        }
        instance.updateRenderData(ctx.partialTick)
        return PoseEvalResult(
            baseClipDriven = evalFrame.baseClipDriven,
            overlaysSuppressed = evalFrame.overlaysSuppressed,
            anyPoseWritten = evalFrame.anyPoseWritten,
        )
    }
}

/** Standard pre-assembled [PosePipeline] configurations. */
object PosePipelines {
    const val PRIORITY_BASE_CLIP = 100
    const val PRIORITY_PROCEDURAL_FALLBACK = 200
    const val PRIORITY_UPPER_BODY_OVERLAY = 300
    const val PRIORITY_HEAD_LOOK = 400
    const val PRIORITY_EXPRESSION = 500
    const val PRIORITY_SPRING_BONE = 600
    const val PRIORITY_SCRIPT_OVERRIDE = 700
    const val PRIORITY_ARM_MASK = 900

    /**
     * Standard character pipeline (NPCs & third-person players):
     * BaseClip -> optional ProceduralFallback -> UpperBodySwing -> HeadLook.
     */
    fun humanoid(
        table: AnimationTable = AnimationTables.DEFAULT_HUMANOID,
        enableProceduralFallback: Boolean = false,
        inertializationHalfLife: Float = BaseClipPoseLayer.DEFAULT_INERTIALIZATION_HALF_LIFE,
    ): PosePipeline = PosePipeline(
        buildList {
            add(BaseClipPoseLayer(table, inertializationHalfLife))
            if (enableProceduralFallback) {
                add(ProceduralHumanoidPoseLayer())
            }
            add(UpperBodySwingLayer())
            add(HeadLookPoseLayer())
        },
    )

    /** Appends first-person arm masking onto [base] for the specified [hand]. */
    fun firstPersonArm(base: PosePipeline, hand: HandSide): PosePipeline =
        base.withLayer(ArmMaskPoseLayer(hand))
}
