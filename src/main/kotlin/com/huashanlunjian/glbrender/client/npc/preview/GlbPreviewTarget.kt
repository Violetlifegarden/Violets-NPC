package com.huashanlunjian.glbrender.client.npc.preview

import com.huashanlunjian.glbrender.client.render.MinecraftGlbRenderHost
import com.huashanlunjian.glbrender.render.engine.ModelRenderRequest
import com.huashanlunjian.glbrender.render.engine.OffscreenRenderSurface
import com.huashanlunjian.glbrender.render.engine.SimpleFrameContext
import com.mojang.blaze3d.systems.RenderSystem
import org.joml.Matrix4f
import top.fifthlight.blazerod.model.RgbaColor
import top.fifthlight.blazerod.render.api.resource.ModelInstance

/**
 * Offscreen target backing the 3D preview screen.
 * Delegates texture ownership, FBO binding, GL state save/restore, and frame-context scoping to the
 * R1 [OffscreenRenderSurface] and [MinecraftGlbRenderHost.engine], while syncing clear-color changes
 * through Minecraft's [RenderSystem.clearColor] cache.
 */
object GlbPreviewTarget {
    /** Square render size; shown in a 180x180 box, so it stays sharp at GUI scale 2. */
    const val SIZE = 384

    private val surface = OffscreenRenderSurface(
        initialWidth = SIZE,
        initialHeight = SIZE,
        label = "glb preview",
        withDepth = true,
        linearFilter = true,
    )
    private val frameContext = SimpleFrameContext()

    /** The color texture id, for sampling the rendered frame in the GUI. Creates the target on first use. */
    fun textureId(): Int = surface.colorTextureId

    fun draw(
        instance: ModelInstance,
        modelMatrix: Matrix4f,
        light: Int,
        tint: RgbaColor,
        materialMode: Int,
        projection: Matrix4f,
        view: Matrix4f,
    ) {
        val engine = MinecraftGlbRenderHost.engine
        // If no world pass ran this frame (e.g. menu screen), make sure uniform arenas are rewound once.
        engine.ensureFrameStarted()
        frameContext.setCamera(projection, view)
        surface.renderWithScope(
            frameContext = frameContext,
            clearColor = OffscreenRenderSurface.TRANSPARENT,
            clearColorSetter = { r, g, b, a -> RenderSystem.clearColor(r, g, b, a) },
        ) {
            engine.drawImmediate(
                request = ModelRenderRequest(
                    instance = instance,
                    modelMatrix = modelMatrix,
                    light = light,
                    tint = tint,
                    materialMode = materialMode,
                ),
                surface = surface,
            )
        }
    }
}
