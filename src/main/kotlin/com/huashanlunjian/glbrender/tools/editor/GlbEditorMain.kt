package com.huashanlunjian.glbrender.tools.editor

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.lwjgl.glfw.Callbacks
import org.lwjgl.glfw.GLFW
import org.lwjgl.glfw.GLFWErrorCallback
import org.lwjgl.opengl.GL
import org.lwjgl.system.MemoryUtil
import top.fifthlight.blazerod.render.common.BlazeRod
import top.fifthlight.blazerod.render.runtime.BlazeRodRuntime
import java.awt.Window
import java.awt.image.BufferedImage
import java.nio.file.Path
import java.util.concurrent.Executors
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import com.huashanlunjian.glbrender.tools.editor.GlbEditorSession.Companion.DEFAULT_PITCH
import com.huashanlunjian.glbrender.tools.editor.GlbEditorSession.Companion.DEFAULT_YAW

/**
 * The standalone animation editor: a Swing window over the offscreen glb-core renderer, with no Minecraft
 * on the classpath beyond the libraries the renderer already links against.
 *
 * Usage:
 *   gradlew glbEditor -Pglb=run/models/arms.glb
 *   gradlew glbEditor -Pglb=run/models/arms.glb -Pstrip=build/strip.png -Pclip=walk -Pframes=8
 *
 * `--strip` renders a contact sheet of one clip instead of opening the window, which is the fast
 * regression check for animation changes.
 */
fun main(args: Array<String>) {
    val options = parseOptions(args)
    val glb = options["glb"]
    if (glb.isNullOrBlank()) {
        System.err.println("usage: --glb=<model.glb> [--clip=<name>] [--strip=<out.png>] [--frames=8] [--size=512]")
        return
    }
    val modelPath = Path.of(glb)
    val size = options["size"]?.toIntOrNull()?.coerceIn(128, 1024) ?: 512

    val window = createHiddenWindow()
    BlazeRodRuntime.register()

    val glExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "glb-editor-gl") }
    val glDispatcher = glExecutor.asCoroutineDispatcher()
    // The loader pins its GPU stage to this dispatcher, so it has to be the thread holding the context.
    BlazeRod.mainDispatcher = glDispatcher

    try {
        runBlocking {
            CoroutineScope(glDispatcher).async {
                GLFW.glfwMakeContextCurrent(window)
                GL.createCapabilities()
                val session = GlbEditorSession(modelPath, size)
                session.load()
                session.warmUpSamplers()
                val target = EditorTarget(size, session)

                val strip = options["strip"]
                if (!strip.isNullOrBlank()) {
                    renderStrip(session, target, Path.of(strip), options["frames"]?.toIntOrNull() ?: 8, options["clip"])
                } else {
                    runWindow(session, target, options["clip"])
                }
            }.await()
        }
    } finally {
        glExecutor.shutdown()
        Callbacks.glfwFreeCallbacks(window)
        GLFW.glfwDestroyWindow(window)
        GLFW.glfwTerminate()
        GLFW.glfwSetErrorCallback(null)?.free()
    }
    // The Swing EDT is not a daemon on every JVM, so a closed window must end the process explicitly.
    System.exit(0)
}

private fun runWindow(session: GlbEditorSession, target: EditorTarget, requestedClip: String?) {
    val initialClip = resolveClip(session, requestedClip)
    session.selectClip(initialClip)

    val ui = EditorUiState().apply {
        clipIndex = initialClip
        duration = session.duration
        distance = session.suggestedDistance()
        targetY = session.suggestedTargetY()
        playing = true
    }
    println("model       = ${session.modelPath}")
    println("nodes       = ${session.bones.size}, clips = ${session.animations.size}")
    session.clipNames.forEachIndexed { index, name ->
        println("  clip[$index] $name (%.2fs)".format(session.animations[index].duration ?: 0f))
    }

    SwingUtilities.invokeAndWait { EditorWindow(session, ui) }

    var appliedEpoch = 0
    var lastNanos = System.nanoTime()
    while (ui.running) {
        val frameStart = System.nanoTime()
        val delta = ((frameStart - lastNanos) / 1e9f).coerceIn(0f, 0.1f)
        lastNanos = frameStart

        if (ui.clipEpoch != appliedEpoch) {
            session.selectClip(ui.clipIndex)
            appliedEpoch = ui.clipEpoch
        }
        session.playing = ui.playing
        val seek = ui.seekSeconds
        if (seek >= 0f) {
            session.seek(seek)
            ui.seekSeconds = -1f
        }
        session.advance(delta)
        ui.time = session.time
        ui.duration = session.duration

        val projection = session.projection()
        val view = session.cameraView(ui.yawDeg, ui.pitchDeg, ui.distance, ui.targetY)
        ui.image = target.draw(projection, view)

        val spent = System.nanoTime() - frameStart
        val remaining = FRAME_NANOS - spent
        if (remaining > 0L) Thread.sleep(remaining / 1_000_000L, (remaining % 1_000_000L).toInt())
    }
    SwingUtilities.invokeAndWait { Window.getWindows().forEach { it.dispose() } }
}

private fun renderStrip(
    session: GlbEditorSession,
    target: EditorTarget,
    output: Path,
    requestedFrames: Int,
    requestedClip: String?,
) {
    val clip = resolveClip(session, requestedClip)
    session.selectClip(clip)
    println("model       = ${session.modelPath}")
    println("clip        = ${session.clipNames.getOrNull(clip) ?: "bind pose"} (%.2fs)".format(session.duration))

    val projection = session.projection()
    val view = session.cameraView(DEFAULT_YAW, DEFAULT_PITCH, session.suggestedDistance(), session.suggestedTargetY())
    println(
        "camera      = targetY=%.3f distance=%.3f".format(session.suggestedTargetY(), session.suggestedDistance())
    )
    // The first pass in a fresh context can bind the lazily built lightmap sampler before its upload lands,
    // which comes out black; one discarded frame warms it up.
    target.draw(projection, view)

    val count = requestedFrames.coerceIn(1, 32)
    val duration = if (session.duration > 0f) session.duration else 1f
    val sheet = BufferedImage(target.size * count, target.size, BufferedImage.TYPE_INT_ARGB)
    val graphics = sheet.createGraphics()
    try {
        for (frame in 0 until count) {
            val time = duration * frame / count
            session.seek(time)
            graphics.drawImage(target.draw(projection, view), frame * target.size, 0, null)
            println("frame ${frame + 1}/$count  t=%.3fs".format(time))
        }
    } finally {
        graphics.dispose()
    }
    output.toAbsolutePath().parent?.toFile()?.mkdirs()
    ImageIO.write(sheet, "png", output.toFile())
    println("written     = ${output.toAbsolutePath()}")
}

private fun resolveClip(session: GlbEditorSession, requestedClip: String?): Int {
    if (session.animations.isEmpty()) return -1
    if (requestedClip.isNullOrBlank()) return 0
    val index = session.animations.indexOfFirst { it.name.equals(requestedClip, true) }
    require(index >= 0) {
        "No clip named '$requestedClip'. Available: ${session.clipNames.joinToString()}"
    }
    return index
}

private fun createHiddenWindow(): Long {
    GLFWErrorCallback.createPrint(System.err).set()
    check(GLFW.glfwInit()) { "glfwInit failed" }
    GLFW.glfwDefaultWindowHints()
    GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE)
    GLFW.glfwWindowHint(GLFW.GLFW_RESIZABLE, GLFW.GLFW_FALSE)
    GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_DEBUG_CONTEXT, GLFW.GLFW_TRUE)
    val window = GLFW.glfwCreateWindow(64, 64, "glbrender editor", MemoryUtil.NULL, MemoryUtil.NULL)
    check(window != MemoryUtil.NULL) { "glfwCreateWindow failed" }
    return window
}

private fun parseOptions(args: Array<String>): Map<String, String> = buildMap {
    for (arg in args) {
        if (!arg.startsWith("--")) continue
        val body = arg.removePrefix("--")
        val separator = body.indexOf('=')
        if (separator < 0) put(body, "") else put(body.substring(0, separator), body.substring(separator + 1))
    }
}

private const val FRAME_NANOS = 16_000_000L
