package com.huashanlunjian.glbrender.client.npc

import com.huashanlunjian.glbrender.npc.net.ScriptCameraPacket
import com.huashanlunjian.glbrender.npc.script.GlbCameraMath
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.phys.Vec3

/**
 * Drives the scripted camera on the client. The server sends one intent ([ScriptCameraPacket]) per shot; this object
 * keeps it and interpolates per frame in real time, so a glide is smooth regardless of server tick rate and a held
 * shot costs no traffic.
 *
 * A shot is stored as an eye point plus a look point. Interpolating points (rather than yaw/pitch) keeps the camera
 * aimed through the whole move, including when the two directions straddle the ±180° yaw seam.
 *
 * Applied from [com.huashanlunjian.glbrender.mixin.GlbCameraMixin] at the end of `Camera.setup`, because that is the
 * one place per frame where both position and rotation are already final and nothing afterwards overwrites them.
 */
object GlbCameraController {
    /** The camera pose for this frame: eye position plus the angles derived from the look point. */
    data class Pose(val position: Vec3, val yaw: Float, val pitch: Float)

    private var active = false
    private var resetting = false
    private var fromPosition = Vec3.ZERO
    private var fromLook = Vec3.ZERO
    private var toPosition = Vec3.ZERO
    private var toLook = Vec3.ZERO
    private var trackId = ScriptCameraPacket.NO_ENTITY
    private var startNanos = 0L
    private var durationNanos = 0L

    /**
     * The world the shot belongs to. Leaving or changing it must drop the shot: the controller keeps no reference to a
     * level, so without this a shot from the last world would grab the camera after the player joins a new one.
     */
    private var boundLevel: ClientLevel? = null

    /** Last pose handed to the camera; the origin of the next glide so a re-aimed shot never snaps. */
    private var lastPosition = Vec3.ZERO
    private var lastLook = Vec3.ZERO

    fun apply(packet: ScriptCameraPacket) {
        val camera = Minecraft.getInstance().gameRenderer.mainCamera
        if (packet.mode == ScriptCameraPacket.MODE_RESET) {
            if (!active) return
            startGlide(lastPosition, lastLook, durationOf(packet.ticks))
            resetting = true
            trackId = ScriptCameraPacket.NO_ENTITY
            if (packet.ticks <= 0) release()
            return
        }

        // Start from what the player actually sees: the live camera when no shot owns it, our last pose otherwise.
        // A reset that is still gliding counts as "ours" too, so a new shot never snaps back to vanilla mid-reset.
        val ownShot = active
        val startPosition = if (ownShot) lastPosition else camera.position
        startGlide(
            startPosition,
            if (ownShot) lastLook else lookPoint(startPosition, camera.yRot, camera.xRot),
            durationOf(packet.ticks),
        )
        resetting = false
        active = true
        boundLevel = Minecraft.getInstance().level
        if (packet.mode == ScriptCameraPacket.MODE_TRACK) {
            // Tracking holds the eye where it is and only glides the aim onto the actor, so it never fights a
            // preceding cameraTo move.
            toPosition = startPosition
            trackId = packet.entityId
            toLook = resolveTrackedEye(packet) ?: Vec3(packet.lookX, packet.lookY, packet.lookZ)
        } else {
            toPosition = Vec3(packet.x, packet.y, packet.z)
            trackId = ScriptCameraPacket.NO_ENTITY
            toLook = Vec3(packet.lookX, packet.lookY, packet.lookZ)
        }
    }

    /** Called once per frame with the vanilla pose; null means "leave the camera alone". */
    fun render(vanillaPosition: Vec3, vanillaYaw: Float, vanillaPitch: Float, partialTick: Float): Pose? {
        if (!active) return null
        val minecraft = Minecraft.getInstance()
        if (minecraft.level !== boundLevel) {
            release()
            return null
        }
        val player = minecraft.player
        if (player == null || !player.isAlive) {
            // The shot belonged to a player who is gone; never leave the camera stuck after a death or respawn.
            release()
            return null
        }

        if (resetting) {
            // Glide toward wherever vanilla put the camera this frame, so handing control back is invisible.
            toPosition = vanillaPosition
            toLook = lookPoint(vanillaPosition, vanillaYaw, vanillaPitch)
        } else if (trackId != ScriptCameraPacket.NO_ENTITY) {
            Minecraft.getInstance().level?.getEntity(trackId)?.let { toLook = it.getEyePosition(partialTick) }
        }

        val progress = progress()
        if (resetting && progress >= 1.0) {
            release()
            return null
        }
        val eased = GlbCameraMath.ease(progress)
        val position = fromPosition.lerp(toPosition, eased)
        val look = fromLook.lerp(toLook, eased)
        lastPosition = position
        lastLook = look
        val angles = GlbCameraMath.lookAngles(position.x, position.y, position.z, look.x, look.y, look.z)
        return Pose(position, angles[0].toFloat(), angles[1].toFloat())
    }

    /** Drops the shot; the camera returns to vanilla control on the next frame. */
    fun release() {
        active = false
        resetting = false
        trackId = ScriptCameraPacket.NO_ENTITY
        durationNanos = 0L
    }

    private fun startGlide(position: Vec3, look: Vec3, duration: Long) {
        fromPosition = position
        fromLook = look
        lastPosition = position
        lastLook = look
        startNanos = System.nanoTime()
        durationNanos = duration
    }

    /** Real time, not game ticks: a shot keeps moving while the game is paused or a screen is open. */
    private fun progress(): Double {
        if (durationNanos <= 0L) return 1.0
        return ((System.nanoTime() - startNanos).toDouble() / durationNanos).coerceIn(0.0, 1.0)
    }

    private fun resolveTrackedEye(packet: ScriptCameraPacket): Vec3? {
        if (packet.mode != ScriptCameraPacket.MODE_TRACK || packet.entityId == ScriptCameraPacket.NO_ENTITY) return null
        return Minecraft.getInstance().level?.getEntity(packet.entityId)?.eyePosition
    }

    private fun durationOf(ticks: Int): Long = ticks.coerceIn(0, ScriptCameraPacket.MAX_TICKS) * NANOS_PER_TICK

    /** The point one block along the vanilla view direction; the inverse of [GlbCameraMath.lookAngles]. */
    private fun lookPoint(eye: Vec3, yawDegrees: Float, pitchDegrees: Float): Vec3 {
        val yaw = Math.toRadians(yawDegrees.toDouble())
        val pitch = Math.toRadians(pitchDegrees.toDouble())
        val horizontal = Math.cos(pitch)
        return eye.add(-Math.sin(yaw) * horizontal, -Math.sin(pitch), Math.cos(yaw) * horizontal)
    }

    private const val NANOS_PER_TICK = 50_000_000L
}
