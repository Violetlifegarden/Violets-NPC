package com.huashanlunjian.glbrender.client.npc

import com.huashanlunjian.glbrender.client.render.MinecraftGlbRenderHost
import com.huashanlunjian.glbrender.client.render.entity.MinecraftAttachmentFrame
import com.huashanlunjian.glbrender.client.render.entity.MinecraftEntityRenderSession
import com.huashanlunjian.glbrender.client.render.entity.NpcRenderAdapter
import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.render.engine.RenderQueue
import com.huashanlunjian.glbrender.render.entity.EntityRenderer
import com.huashanlunjian.glbrender.render.entity.EntityRenderPose
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.logging.LogUtils
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.MultiBufferSource
import org.joml.Vector3d

/**
 * Renderer-side glue for [GlbNpc]: one shared [EntityRenderer] over [NpcRenderAdapter] plus the
 * [GlbNpcAttachments] session.
 *
 * Per-entity instance pooling, pose evaluation, the camera-relative body matrix and the batched
 * submission all live in `:glb-core`; this object only feeds the current frame in and owns the
 * lifecycle hooks (prune on world change, release on disconnect).
 */
object GlbNpcModels {
    private val LOGGER = LogUtils.getLogger()

    private val renderer = EntityRenderer(
        assets = GlbModelRegistry.assetManager,
        adapter = NpcRenderAdapter,
        engine = MinecraftGlbRenderHost.engine,
        queue = RenderQueue.WORLD_BATCHED,
        modifier = NpcFlashModifier,
    )

    private val session: MinecraftEntityRenderSession<GlbNpc> =
        MinecraftEntityRenderSession(GlbNpcAttachments.create())

    /** Reused per-frame camera origin (the renderer takes doubles to keep far-from-origin precision). */
    private val cameraOrigin = Vector3d()

    fun draw(
        entity: GlbNpc,
        partialTick: Float,
        packedLight: Int,
        poseStack: PoseStack,
        bufferSource: MultiBufferSource,
    ) {
        val minecraft = Minecraft.getInstance()
        val camera = minecraft.gameRenderer.mainCamera
        val gameTick = minecraft.level?.gameTime ?: entity.tickCount.toLong()
        val origin = cameraOrigin.set(camera.position.x, camera.position.y, camera.position.z)
        val frame = MinecraftAttachmentFrame(
            poseStack = poseStack,
            bufferSource = bufferSource,
            cameraOrientation = minecraft.entityRenderDispatcher.cameraOrientation(),
        )
        try {
            renderer.submit(entity, gameTick, partialTick, packedLight, origin) { context ->
                session.render(context, frame)
            }
        } catch (error: RuntimeException) {
            LOGGER.error("glbrender: npc draw failed", error)
        }
    }

    /** Resolved geometry for this NPC (name-tag lift, mark/bubble anchors), or null before load. */
    fun placementOf(entity: GlbNpc, partialTick: Float): EntityRenderPose? {
        val camera = Minecraft.getInstance().gameRenderer.mainCamera
        return renderer.placementOf(
            entity,
            partialTick,
            cameraOrigin.set(camera.position.x, camera.position.y, camera.position.z),
        )
    }

    /** Releases every cached instance immediately (e.g. when leaving a world). */
    fun clearAll() = renderer.clear()

    /** Releases handles for NPCs that left the client level. Called once per frame from AFTER_SKY. */
    fun pruneRemoved() {
        if (Minecraft.getInstance().level == null) {
            renderer.clear()
            return
        }
        renderer.pruneRemoved()
    }
}
