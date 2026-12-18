package com.huashanlunjian.glbrender.client.dev

import com.huashanlunjian.glbrender.client.render.GlbRenderTuning
import com.huashanlunjian.glbrender.client.render.MinecraftGlbRenderHost
import com.huashanlunjian.glbrender.render.asset.ModelAssetManager
import com.huashanlunjian.glbrender.render.asset.ModelInstanceHandle
import com.huashanlunjian.glbrender.render.engine.ModelRenderRequest
import com.huashanlunjian.glbrender.render.engine.RenderSurface
import com.mojang.logging.LogUtils
import net.minecraft.client.Camera
import net.minecraft.client.Minecraft
import org.joml.Matrix4f
import org.joml.Vector3d
import kotlin.math.sqrt

/**
 * `-Dglbrender.replacePlayer=false` debug probe: draws one model at a fixed spot beside the player.
 *
 * This exists only to eyeball a GLB against live lighting and the real world render target; it is not
 * part of the entity rendering path and deliberately bypasses [com.huashanlunjian.glbrender.render.entity.EntityRenderer].
 */
class ProbeModelRenderer(
    private val assetManager: ModelAssetManager,
    private val modelId: String,
    private val tuning: GlbRenderTuning = GlbRenderTuning,
) {
    private val handle = ModelInstanceHandle(assetManager)
    private var origin: Vector3d? = null
    private var loggedTarget = false

    /** Draws the probe model and returns true when it submitted a draw. */
    fun draw(
        camera: Camera,
        surface: RenderSurface,
        renderTick: Int,
        modelView: Matrix4f,
    ): Boolean {
        val (_, instance) = handle.acquire(modelId) ?: return false
        val anchor = anchor(camera)
        if (!loggedTarget) {
            loggedTarget = true
            val signature = surface.signature()
            LOGGER.info(
                "glbrender: game target {}x{} color texture {} depth texture {}",
                signature.width, signature.height, signature.colorTextureId, signature.depthTextureId,
            )
        }
        instance.updateRenderData(renderTick.toFloat())
        val cameraPosition = camera.position
        MinecraftGlbRenderHost.withModelView(modelView) {
            MinecraftGlbRenderHost.engine.drawImmediate(
                request = ModelRenderRequest(
                    instance = instance,
                    modelMatrix = Matrix4f().translation(
                        (anchor.x - cameraPosition.x).toFloat(),
                        (anchor.y - cameraPosition.y).toFloat(),
                        (anchor.z - cameraPosition.z).toFloat(),
                    ),
                    light = FULL_BRIGHT,
                    depthTest = !tuning.ignoreDepth,
                ),
                surface = surface,
            )
        }
        return true
    }

    /** Releases the probe instance (session reset). */
    fun clear() = handle.release()

    private fun anchor(camera: Camera): Vector3d {
        val player = camera.entity ?: Minecraft.getInstance().player
        val feet = player?.position() ?: camera.position
        val look = camera.lookVector
        var forwardX = look.x.toDouble()
        var forwardZ = look.z.toDouble()
        val length = sqrt(forwardX * forwardX + forwardZ * forwardZ)
        if (length < 1.0e-6) {
            forwardX = 0.0
            forwardZ = 1.0
        } else {
            forwardX /= length
            forwardZ /= length
        }
        val anchor = Vector3d(
            feet.x + forwardX * FRONT_OFFSET - forwardZ * SIDE_OFFSET,
            feet.y,
            feet.z + forwardZ * FRONT_OFFSET + forwardX * SIDE_OFFSET,
        )
        if (origin == null) {
            origin = anchor
            LOGGER.info("glbrender: drawing the test model beside the player at {}", anchor)
        }
        return anchor
    }

    private companion object {
        val LOGGER = LogUtils.getLogger()
        const val FULL_BRIGHT = 15728880
        const val SIDE_OFFSET = 1.0
        const val FRONT_OFFSET = 2.0
    }
}
