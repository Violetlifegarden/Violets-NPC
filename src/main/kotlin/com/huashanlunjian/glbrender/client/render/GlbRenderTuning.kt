package com.huashanlunjian.glbrender.client.render

import com.huashanlunjian.glbrender.render.entity.HeldItemPlacement

/**
 * Single authoritative reader for the `-Dglbrender.*` developer knobs.
 *
 * Values are read once when this object is first touched, which is what the previous per-class
 * `System.getProperty` reads effectively did. Keeping them in one place means a consumer never has to
 * know how a knob is spelled, and the defaults are documented next to their only definition.
 */
object GlbRenderTuning {
    /** `-Dglbrender.capture=true` diffs a drawn frame against a model-free baseline and writes two PNGs. */
    val capture: Boolean = boolean("glbrender.capture", false)

    /** `-Dglbrender.autoJoin=true` creates and enters a flat creative test world on startup. */
    val autoJoin: Boolean = boolean("glbrender.autoJoin", false)

    /** `-Dglbrender.ignoreDepth=true` draws the GLB without depth testing (see-through debugging). */
    val ignoreDepth: Boolean = boolean("glbrender.ignoreDepth", false)

    /** `-Dglbrender.replacePlayer=false` swaps the player replacement for the probe model beside the player. */
    val replacePlayer: Boolean = boolean("glbrender.replacePlayer", true)

    /** Extra yaw applied to the player replacement, on top of the entity facing (default 180). */
    val yawOffset: Float = float("glbrender.yawOffset", 180f)

    /** `-Dglbrender.diag.heartbeat=true` logs target/FBO/projection state every 120 drawn frames. */
    val diagHeartbeat: Boolean = boolean("glbrender.diag.heartbeat", false)

    /** `-Dglbrender.clips=false` disables clip playback and uses the procedural fallback only. */
    val clipsEnabled: Boolean = boolean("glbrender.clips", true)

    /** `-Dglbrender.thirdPerson=true` forces the camera into third person once a level is loaded. */
    val forceThirdPerson: Boolean = boolean("glbrender.thirdPerson", false)

    /** `-Dglbrender.fp.mode=off|arm` (default `arm`): whether the first-person arm pass replaces the vanilla arm. */
    val firstPersonMode: String = string("glbrender.fp.mode", "arm")

    /** `-Dglbrender.heldItems=false` hides the socket-resolved held items. */
    val heldItems: Boolean = boolean("glbrender.heldItems", true)

    /** `-Dglbrender.smokeTest=true` runs the one-shot GL-context + shader-resource check on the first world frame. */
    val smokeTest: Boolean = boolean("glbrender.smokeTest", false)

    /** `-Dglbrender.model=<path|name>` selects the player-replacement model (resolved against the game dir). */
    val playerModel: String? = string("glbrender.model").takeIf { it.isNotBlank() }

    /** Frame budget before [DevCaptureHarness] gives up on ever seeing a draw. */
    const val CAPTURE_AFTER_FRAMES: Int = 40

    /** Tick budget for the capture watchdog. */
    const val WATCHDOG_TICKS: Int = 3600

    /** Held-item tuning shared by every consumer (defaults match the previous player path). */
    fun heldItemPlacement(): HeldItemPlacement = HeldItemPlacement(
        scale = float("glbrender.heldItem.scale", HeldItemPlacement().scale),
        offsetX = float("glbrender.heldItem.offsetX", 0f),
        offsetY = float("glbrender.heldItem.offsetY", 0f),
        offsetZ = float("glbrender.heldItem.offsetZ", 0f),
        rotXDeg = float("glbrender.heldItem.rotX", 0f),
        rotYDeg = float("glbrender.heldItem.rotY", 0f),
        rotZDeg = float("glbrender.heldItem.rotZ", 0f),
    )

    private fun boolean(name: String, fallback: Boolean): Boolean =
        System.getProperty(name)?.toBooleanStrictOrNull() ?: fallback

    private fun float(name: String, fallback: Float): Float =
        System.getProperty(name)?.toFloatOrNull() ?: fallback

    private fun string(name: String, fallback: String? = null): String =
        System.getProperty(name) ?: fallback.orEmpty()
}
