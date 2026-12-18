package com.huashanlunjian.glbrender.render.entity

import com.huashanlunjian.glbrender.render.asset.ModelAsset
import com.huashanlunjian.glbrender.render.pose.PoseContext
import com.huashanlunjian.glbrender.render.pose.PoseEvalResult
import com.huashanlunjian.glbrender.render.pose.PosePipeline

/**
 * Model placement for one entity: the descriptor's base transform plus any per-entity override.
 * All units are world units / degrees; the renderer applies them in this order:
 * `translate(pos - camera) * rotateY(180 - facingYaw + yawOffsetDeg) * scale * translate(0, groundOffsetY, 0)`.
 */
data class EntityPlacement(
    val scale: Float = 1f,
    val yawOffsetDeg: Float = 0f,
    /** Model-local vertical offset applied *after* [scale]; 0 leaves the model where it loads. */
    val groundOffsetY: Float = 0f,
)

/**
 * Un-scaled vanilla-style bounding box plus the interpolated world position.
 * Reused per entity as scratch; only valid until the next call that fills it.
 */
class EntityBody(
    var x: Double = 0.0,
    var y: Double = 0.0,
    var z: Double = 0.0,
    var width: Float = 0.6f,
    var height: Float = 1.8f,
)

/**
 * Everything an [EntityRenderer] needs from a consumer type (NPC, player, or any future GLB entity).
 *
 * All functions are synchronous, side-effect free reads evaluated on the render thread. The renderer
 * owns instance pooling, pose evaluation, matrix composition, and submission; an adapter only answers
 * "which model", "where is it", "what pose", "how does it look".
 *
 * [T] is intentionally unconstrained so this contract (and its tests) stay free of Minecraft types.
 */
interface EntityRenderAdapter<T> {
    /** Stable per-entity pool key (a UUID in practice). */
    fun keyOf(entity: T): Any

    /** Model id to draw, or null to draw nothing (no model configured / not ready). */
    fun modelIdOf(entity: T): String?

    /** Placement for the resolved [modelId]. */
    fun placementOf(entity: T, modelId: String): EntityPlacement

    /** Pure pose input for this frame (locomotion, head aim, forced clip, clock). */
    fun poseOf(entity: T, gameTick: Long, partialTick: Float): PoseContext

    /** Pose pipeline to run for this entity (usually a shared instance). */
    fun pipelineOf(entity: T): PosePipeline

    /** Appearance before [VisualModifier]s run. */
    fun appearanceOf(entity: T, packedLight: Int): EntityAppearance

    /**
     * Yaw the model should face, in degrees.
     *
     * Called *after* the pose evaluation so a rig with no head bone can fall back to the head yaw when
     * the base clip drives the skeleton. [asset] and [pose] are null when only geometry is requested
     * (frustum culling, name-tag lift) — an adapter must then answer from entity state alone.
     */
    fun facingYawDegreesOf(entity: T, partialTick: Float, asset: ModelAsset?, pose: PoseEvalResult?): Float

    /** Fills [out] with the interpolated position and the un-scaled bounding box. */
    fun bodyOf(entity: T, partialTick: Float, out: EntityBody): EntityBody

    /** True when the entity left the world, so pooled instances can be released. */
    fun isRemoved(entity: T): Boolean = false
}
