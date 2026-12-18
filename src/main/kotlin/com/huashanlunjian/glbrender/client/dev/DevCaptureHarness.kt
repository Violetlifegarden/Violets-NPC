package com.huashanlunjian.glbrender.client.dev

import com.huashanlunjian.glbrender.client.render.GlbRenderTuning
import com.huashanlunjian.glbrender.render.engine.RenderSurface
import com.mojang.blaze3d.platform.NativeImage
import com.mojang.logging.LogUtils
import net.minecraft.client.CameraType
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.worldselection.WorldOpenFlows
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.Difficulty
import net.minecraft.world.level.GameRules
import net.minecraft.world.level.GameType
import net.minecraft.world.level.LevelSettings
import net.minecraft.world.level.WorldDataConfiguration
import net.minecraft.world.level.levelgen.WorldOptions
import net.minecraft.world.level.levelgen.presets.WorldPresets
import net.neoforged.fml.loading.FMLPaths
import org.lwjgl.opengl.GL11
import top.fifthlight.blazerod.gl.Gl
import java.io.BufferedReader
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Developer harness extracted from the client entry point: auto world join, capture watchdog, the
 * drawn-vs-baseline pixel diff, and the startup smoke test that used to live in a mixin.
 *
 * Everything here is `-Dglbrender.*` gated and inert in a normal session.
 */
class DevCaptureHarness(private val tuning: GlbRenderTuning = GlbRenderTuning) {
    /** Frames in which a GLB was actually submitted; drives the capture trigger and the heartbeat. */
    var drawnFrames: Int = 0
        private set

    private var clientTicks = 0
    private var joinStarted = false
    private var cameraForced = false
    private var drawnPixels: ByteBuffer? = null
    private var awaitingBaseline = false
    private var captureBroken = false
    private var smokeTestDone = false
    private var smokeTestAttempts = 0

    /** Records one successfully submitted model (world or first-person). */
    fun onModelDrawn() {
        drawnFrames++
    }

    /** Per-client-tick maintenance: logging, forced camera, watchdog, auto join. */
    fun onClientTick(minecraft: Minecraft) {
        if (minecraft.level != null && ++clientTicks % 100 == 0) {
            LOGGER.info("glbrender: fps={} drawnFrames={}", minecraft.fps, drawnFrames)
        }
        if (tuning.forceThirdPerson && minecraft.level != null && !cameraForced) {
            cameraForced = true
            minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK)
            LOGGER.info("glbrender: forced third-person camera")
        }
        if (tuning.capture && clientTicks > GlbRenderTuning.WATCHDOG_TICKS) {
            LOGGER.error("glbrender: no model drawn after {} ticks, quitting", GlbRenderTuning.WATCHDOG_TICKS)
            minecraft.stop()
            return
        }
        if (!tuning.autoJoin || joinStarted || minecraft.level != null || minecraft.gui == null) return
        joinStarted = true
        minecraft.execute { createAndJoinWorld(minecraft) }
    }

    /**
     * Player-replacement capture tick. Runs from the AFTER_ENTITIES hook, i.e. after the model was
     * enqueued but before the world batch is flushed, so the read-back is the world without the GLB.
     */
    fun onPlayerSubmitted(minecraft: Minecraft, surface: RenderSurface) {
        if (!tuning.capture || captureBroken) return
        if (drawnFrames >= GlbRenderTuning.CAPTURE_AFTER_FRAMES && !awaitingBaseline && drawnPixels == null) {
            drawnPixels = readTarget(surface)
            awaitingBaseline = true
            return
        }
        if (awaitingBaseline && drawnPixels != null) {
            awaitingBaseline = false
            verifyAgainstBaseline(minecraft, surface)
        }
    }

    /** Probe path: verifies the previous frame's snapshot before this frame's model is drawn. */
    fun beforeProbeDraw(minecraft: Minecraft, surface: RenderSurface) {
        if (!tuning.capture || captureBroken) return
        if (awaitingBaseline && drawnPixels != null) {
            awaitingBaseline = false
            verifyAgainstBaseline(minecraft, surface)
        }
    }

    /** Probe path: snapshots the drawn frame once the model has been submitted. */
    fun afterProbeDraw(minecraft: Minecraft, surface: RenderSurface) {
        if (!tuning.capture || captureBroken) return
        if (drawnFrames == GlbRenderTuning.CAPTURE_AFTER_FRAMES && drawnPixels == null) {
            drawnPixels = readTarget(surface)
            awaitingBaseline = true
        }
    }

    /**
     * One-shot check that the mod can drive Minecraft's GL context directly and read its own shader
     * assets through the resource manager. Replaces the old update-title smoke-test mixin (which also
     * carried this check); gated by `-Dglbrender.smokeTest=true`.
     */
    fun maybeRunSmokeTest(minecraft: Minecraft) {
        if (!tuning.smokeTest || smokeTestDone) return
        if (minecraft.level == null) return
        if (smokeTestAttempts++ > SMOKE_TEST_TIMEOUT_FRAMES) {
            smokeTestDone = true
            LOGGER.error("glbrender: smoke test gave up after {} attempts", SMOKE_TEST_TIMEOUT_FRAMES)
            return
        }
        try {
            runSmokeTest(minecraft)
            smokeTestDone = true
        } catch (error: Exception) {
            LOGGER.warn("glbrender: smoke test attempt failed: {}", error.toString())
        } catch (error: UnsatisfiedLinkError) {
            LOGGER.warn("glbrender: smoke test attempt failed: {}", error.toString())
        }
    }

    private fun runSmokeTest(minecraft: Minecraft) {
        LOGGER.info("[glbrender] render channel OK")
        Gl.init()
        val glVersion = GL11.glGetString(GL11.GL_VERSION)
        LOGGER.info(
            "[glbrender] gl context = {}.{}, version=[{}], ssbo={}, tbo={}, labels={}",
            Gl.majorVersion, Gl.minorVersion, glVersion,
            Gl.isSsboSupported, Gl.isTextureBufferSupported, Gl.isDebugLabelsSupported,
        )
        check(glVersion != null) { "no OpenGL context on the render thread" }

        val shader = ResourceLocation.fromNamespaceAndPath("blazerod", "shaders/core/unlit.vsh")
        val firstLine = minecraft.resourceManager.getResource(shader)
            .map { resource ->
                resource.openAsReader().use { reader -> reader.readLine() }.orEmpty()
            }
            .orElse("")
        LOGGER.info("[glbrender] resource pack channel = {}", firstLine)
        check(firstLine.isNotBlank()) { "$shader is not readable through the resource manager" }
    }

    private fun createAndJoinWorld(minecraft: Minecraft) {
        try {
            LOGGER.info("glbrender: creating world {}", WORLD_NAME)
            WorldOpenFlows(minecraft, minecraft.levelSource).createFreshLevel(
                WORLD_NAME,
                LevelSettings(
                    WORLD_NAME,
                    GameType.CREATIVE,
                    true,
                    Difficulty.PEACEFUL,
                    false,
                    GameRules(),
                    WorldDataConfiguration.DEFAULT,
                ),
                WorldOptions(SEED, true, false),
                { WorldPresets.createNormalWorldDimensions(it) },
                null,
            )
        } catch (error: Throwable) {
            LOGGER.error("glbrender: could not create the test world", error)
        }
    }

    private fun readTarget(surface: RenderSurface): ByteBuffer {
        val pixels = ByteBuffer.allocateDirect(surface.width * surface.height * 4).order(ByteOrder.nativeOrder())
        surface.readColorRgba(pixels)
        return pixels
    }

    private fun verifyAgainstBaseline(minecraft: Minecraft, surface: RenderSurface) {
        try {
            val withModel = drawnPixels ?: return
            val baseline = readTarget(surface)
            val width = surface.width
            val height = surface.height

            var changed = 0
            var minX = width
            var maxX = -1
            var minY = height
            var maxY = -1
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val offset = (y * width + x) * 4
                    if ((0 until 4).any { withModel.get(offset + it) != baseline.get(offset + it) }) {
                        changed++
                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                    }
                }
            }
            LOGGER.info(
                "glbrender: {} of {} pixels changed by the draw, box={}..{}",
                changed, width * height,
                if (maxX < 0) "none" else "$minX,$minY",
                if (maxX < 0) "none" else "$maxX,$maxY",
            )
            writePng(withModel, width, height, "glbrender-capture.png")
            writePng(baseline, width, height, "glbrender-baseline.png")
            minecraft.stop()
        } catch (error: Throwable) {
            captureBroken = true
            LOGGER.error("glbrender: capture failed", error)
        }
    }

    private fun writePng(pixels: ByteBuffer, width: Int, height: Int, name: String) {
        val image = NativeImage(NativeImage.Format.RGBA, width, height, false)
        for (y in 0 until height) {
            val row = (height - 1 - y) * width * 4
            for (x in 0 until width) {
                val offset = row + x * 4
                image.setPixelRGBA(
                    x, y,
                    (pixels.get(offset).toInt() and 0xFF) or
                        ((pixels.get(offset + 1).toInt() and 0xFF) shl 8) or
                        ((pixels.get(offset + 2).toInt() and 0xFF) shl 16) or
                        ((pixels.get(offset + 3).toInt() and 0xFF) shl 24),
                )
            }
        }
        val output = FMLPaths.GAMEDIR.get().resolve(name).toFile()
        image.writeToFile(output)
        image.close()
        LOGGER.info("glbrender: wrote capture {}", output.absolutePath)
    }

    private companion object {
        val LOGGER = LogUtils.getLogger()
        const val WORLD_NAME = "glbrender-test"
        const val SEED = 20261016L
        const val SMOKE_TEST_TIMEOUT_FRAMES = 600
    }
}
