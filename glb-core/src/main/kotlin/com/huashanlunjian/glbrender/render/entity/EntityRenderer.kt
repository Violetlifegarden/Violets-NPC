package com.huashanlunjian.glbrender.render.entity

import com.huashanlunjian.glbrender.render.asset.ModelAsset
import com.huashanlunjian.glbrender.render.asset.ModelAssetManager
import com.huashanlunjian.glbrender.render.asset.ModelInstancePool
import com.huashanlunjian.glbrender.render.engine.GlbRenderEngine
import com.huashanlunjian.glbrender.render.engine.ModelRenderRequest
import com.huashanlunjian.glbrender.render.engine.RenderQueue
import com.huashanlunjian.glbrender.render.pose.PoseEvalResult
import com.huashanlunjian.glbrender.render.pose.PosePipeline
import com.huashanlunjian.glbrender.render.pose.PoseRuntimeState
import org.joml.Vector3d
import top.fifthlight.blazerod.render.api.resource.ModelInstance

/**
 * Everything an attachment renderer needs about one submitted entity.
 * [pose] is the renderer's per-entity scratch and is only valid during the callback.
 */
class EntityRenderContext<T>(
    val entity: T,
    val asset: ModelAsset,
    val instance: ModelInstance,
    val pose: EntityRenderPose,
    val appearance: EntityAppearance,
    val partialTick: Float,
    val packedLight: Int,
)

/**
 * Shared "entity -> one frame of drawing" implementation for every GLB actor in the game.
 *
 * Owns the per-entity [ModelInstancePool] (RefCount-safe, hot-reload aware), runs the consumer's
 * [PosePipeline], composes the camera-relative body matrix, applies the [VisualModifier] chain, and
 * submits a [ModelRenderRequest] to the chosen [RenderQueue]. Consumers (NPC, player, future entity
 * types) only implement [EntityRenderAdapter].
 *
 * Not thread-safe: all calls must run on the thread owning the active OpenGL context, between
 * [GlbRenderEngine.beginFrame] and the matching queue flush.
 */
class EntityRenderer<T>(
    private val assets: ModelAssetManager,
    private val adapter: EntityRenderAdapter<T>,
    private val engine: GlbRenderEngine,
    private val queue: RenderQueue = RenderQueue.WORLD_BATCHED,
    private val modifier: VisualModifier<T> = VisualModifiers.none(),
) : AutoCloseable {
    private inner class Runtime {
        val poseState = PoseRuntimeState()
        val pose = EntityRenderPose()
        val body = EntityBody()
        var entity: T? = null
    }

    private val pool = ModelInstancePool<Any, Runtime>(assets) { Runtime() }

    /** Used only by [placementOf] for entities that have no pooled runtime yet. */
    private val loosePose = EntityRenderPose()
    private val looseBody = EntityBody()

    /** Number of pooled entities currently holding an instance. */
    val size: Int
        get() = pool.size

    /**
     * Resolves the asset, evaluates the pose, composes the body matrix, applies [modifier] and
     * enqueues one draw. Returns the frame geometry (still owned by this renderer), or null while the
     * model asset is not loaded yet.
     *
     * [onPresented] runs after a successful submission so attachments (held items, mark rows, speech
     * bubbles) can read the posed [ModelInstance]; it is not called when the appearance is invisible.
     */
    fun submit(
        entity: T,
        gameTick: Long,
        partialTick: Float,
        packedLight: Int,
        camera: Vector3d,
        onPresented: ((EntityRenderContext<T>) -> Unit)? = null,
    ): EntityRenderPose? {
        val modelId = adapter.modelIdOf(entity) ?: return null
        val entry = pool.getOrCreate(adapter.keyOf(entity))
        val runtime = entry.state
        runtime.entity = entity
        val (asset, instance) = entry.handle.acquire(modelId) { _, _ ->
            runtime.poseState.reset()
        } ?: return null

        val poseContext = adapter.poseOf(entity, gameTick, partialTick)
        val pipeline: PosePipeline = adapter.pipelineOf(entity)
        val evaluated = pipeline.evaluate(asset, instance, runtime.poseState, poseContext)
        val pose = computePose(entity, modelId, partialTick, camera, asset, evaluated, runtime.body, runtime.pose)

        val appearance = modifier.apply(entity, adapter.appearanceOf(entity, packedLight))
        if (!appearance.visible) return pose

        engine.enqueue(
            queue,
            ModelRenderRequest(
                instance = instance,
                modelMatrix = pose.bodyMatrix,
                light = appearance.light,
                overlay = appearance.overlay,
                tint = appearance.tint,
                materialMode = appearance.materialMode,
                depthTest = appearance.depthTest,
            ),
        )
        onPresented?.invoke(
            EntityRenderContext(entity, asset, instance, pose, appearance, partialTick, packedLight),
        )
        return pose
    }

    /**
     * Geometry only: no pose evaluation, no submission, no pool entry creation.
     * Used by frustum culling, name-tag lift and shadow radius, where only scale/height/yaw matter.
     * Returns null when the entity has no model id. The returned pose is shared scratch — read it now.
     */
    fun placementOf(entity: T, partialTick: Float, camera: Vector3d): EntityRenderPose? {
        val modelId = adapter.modelIdOf(entity) ?: return null
        val entry = pool.get(adapter.keyOf(entity))
        val runtime = entry?.state
        val asset = entry?.handle?.asset
        return if (runtime != null) {
            computePose(entity, modelId, partialTick, camera, asset, null, runtime.body, runtime.pose)
        } else {
            computePose(entity, modelId, partialTick, camera, null, null, looseBody, loosePose)
        }
    }

    /** Releases pooled instances for entities matching [predicate] (typically "left the level"). */
    fun pruneIf(predicate: (T) -> Boolean) {
        if (pool.size == 0) return
        pool.pruneIf { _, entry ->
            val entity = entry.state.entity ?: return@pruneIf true
            predicate(entity)
        }
    }

    /** Convenience wrapper around [pruneIf] using [EntityRenderAdapter.isRemoved]. */
    fun pruneRemoved() = pruneIf { adapter.isRemoved(it) }

    /** Releases one entity's instance and pose state. */
    fun remove(key: Any) = pool.remove(key)

    /** Releases every pooled instance and pose state (world unload, session reset). */
    fun clear() = pool.clear()

    override fun close() = clear()

    private fun computePose(
        entity: T,
        modelId: String,
        partialTick: Float,
        camera: Vector3d,
        asset: ModelAsset?,
        poseResult: PoseEvalResult?,
        body: EntityBody,
        out: EntityRenderPose,
    ): EntityRenderPose {
        val placement = adapter.placementOf(entity, modelId)
        adapter.bodyOf(entity, partialTick, body)
        val facingYaw = adapter.facingYawDegreesOf(entity, partialTick, asset, poseResult)
        val yawRadians = Math.toRadians((180.0 - facingYaw + placement.yawOffsetDeg).toDouble()).toFloat()

        out.bodyMatrix
            .identity()
            .translation(
                (body.x - camera.x).toFloat(),
                (body.y - camera.y).toFloat(),
                (body.z - camera.z).toFloat(),
            )
            .rotateY(yawRadians)
            .scale(placement.scale)
            .translate(0f, placement.groundOffsetY, 0f)
        out.yawRadians = yawRadians
        out.scale = placement.scale
        out.groundOffsetY = placement.groundOffsetY
        out.bodyHeight = body.height
        val rawTopY = asset?.localTopY ?: body.height
        out.modelTopHeight = placement.scale * (placement.groundOffsetY + rawTopY)
        out.baseClipDriven = poseResult?.baseClipDriven ?: false
        return out
    }
}
