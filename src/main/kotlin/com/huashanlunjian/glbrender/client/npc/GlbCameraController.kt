package com.huashanlunjian.glbrender.client.npc

import com.huashanlunjian.glbrender.npc.net.ScriptCameraLensPacket
import com.huashanlunjian.glbrender.npc.net.ScriptCameraPacket
import com.huashanlunjian.glbrender.npc.script.GlbCameraMath
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3

/**
 * Drives the scripted camera on the client. The server sends one intent ([ScriptCameraPacket]) per shot; this object
 * keeps it and interpolates per frame in real time, so a glide is smooth regardless of server tick rate and a held
 * shot costs no traffic.
 *
 * A shot is stored as an eye point plus a look point. Interpolating points (rather than yaw/pitch) keeps the camera
 * aimed through the whole move, including when the two directions straddle the ±180° yaw seam.
 *
 * The lens (FOV, roll, obstacle avoidance) is a second, independent layer ([ScriptCameraLensPacket]): it outlives a
 * shot, so a scene can zoom in on one shot and keep the zoom on the next, and it can be used with no shot at all.
 *
 * Applied from [com.huashanlunjian.glbrender.mixin.GlbCameraMixin] at the end of `Camera.setup`, because that is the
 * one place per frame where both position and rotation are already final and nothing afterwards overwrites them. The
 * FOV half is applied from `ViewportEvent.ComputeFov` instead, because that is where the frame's field of view is
 * decided.
 */
object GlbCameraController {
    /** The camera pose for this frame: eye position plus the angles derived from the look point. */
    data class Pose(val position: Vec3, val yaw: Float, val pitch: Float, val roll: Float)

    private var active = false
    private var resetting = false
    private var fromPosition = Vec3.ZERO
    private var fromLook = Vec3.ZERO
    private var toPosition = Vec3.ZERO
    private var toLook = Vec3.ZERO
    private var trackId = ScriptCameraPacket.NO_ENTITY

    /** Possessed entity (MODE_ATTACH). While set, the eye and the aim are re-read from its head every frame. */
    private var attachId = ScriptCameraPacket.NO_ENTITY

    /** Framing shot actors (MODE_FRAME). While non-empty, the aim is their eye centroid, re-read every frame. */
    private var frameIds: List<Int> = emptyList()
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

    /** FOV: [fovTarget] NaN means "fade back to whatever vanilla chose this frame". */
    private var fovActive = false
    private var fovFrom = 0.0
    private var fovTarget = Double.NaN
    private var fovStartNanos = 0L
    private var fovDurationNanos = 0L
    private var fovLast = 0.0
    private var lastVanillaFov = Double.NaN

    /** Roll: degrees around the view axis. Zero when no shot asks for a Dutch angle. */
    private var rollActive = false
    private var rollFrom = 0f
    private var rollTarget = 0f
    private var rollStartNanos = 0L
    private var rollDurationNanos = 0L
    private var rollLast = 0f

    /** Obstacle avoidance: fraction of the eye->desired segment currently usable, snapped in, eased back out. */
    private var obstacleEnabled = false
    private var obstacleFraction = 1.0
    private var obstacleLastNanos = 0L

    fun apply(packet: ScriptCameraPacket) {
        val camera = Minecraft.getInstance().gameRenderer.mainCamera
        if (packet.mode == ScriptCameraPacket.MODE_RESET) {
            // The lens is handed back with the camera, even when no shot is active (a zoom-only scene still used it).
            resetLens(packet.ticks)
            if (!active) return
            startGlide(lastPosition, lastLook, durationOf(packet.ticks))
            resetting = true
            trackId = ScriptCameraPacket.NO_ENTITY
            attachId = ScriptCameraPacket.NO_ENTITY
            frameIds = emptyList()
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
        // A new shot re-evaluates clearance from scratch; the raycast below snaps it in on the very first frame.
        obstacleFraction = 1.0
        if (packet.mode == ScriptCameraPacket.MODE_ATTACH) {
            // Possession has no fixed target: render() re-reads the actor's eyes and head every frame. The glide only
            // supplies the entry move, so the shot keeps following the actor while it walks or turns.
            attachId = packet.entityId
            trackId = ScriptCameraPacket.NO_ENTITY
            frameIds = emptyList()
            toPosition = startPosition
            toLook = lastLook
        } else if (packet.mode == ScriptCameraPacket.MODE_FRAME) {
            // A fixed eye whose aim is the actors' centroid: both the eye (once) and the look point (every frame) are
            // known, so a wide shot cannot lose an actor that walks out of where it stood when the shot was cut.
            toPosition = Vec3(packet.x, packet.y, packet.z)
            toLook = centroid(packet.focusIds, 1.0f) ?: lastLook
            trackId = ScriptCameraPacket.NO_ENTITY
            attachId = ScriptCameraPacket.NO_ENTITY
            frameIds = packet.focusIds
        } else if (packet.mode == ScriptCameraPacket.MODE_TRACK) {
            // Tracking holds the eye where it is and only glides the aim onto the actor, so it never fights a
            // preceding cameraTo move.
            toPosition = startPosition
            trackId = packet.entityId
            attachId = ScriptCameraPacket.NO_ENTITY
            frameIds = emptyList()
            toLook = resolveTrackedEye(packet) ?: Vec3(packet.lookX, packet.lookY, packet.lookZ)
        } else {
            toPosition = Vec3(packet.x, packet.y, packet.z)
            trackId = ScriptCameraPacket.NO_ENTITY
            attachId = ScriptCameraPacket.NO_ENTITY
            frameIds = emptyList()
            toLook = Vec3(packet.lookX, packet.lookY, packet.lookZ)
        }
    }

    /** Applies a lens intent. Fields left at their sentinel keep their current value, so one verb sends one change. */
    fun applyLens(packet: ScriptCameraLensPacket) {
        val now = System.nanoTime()
        val duration = durationOf(packet.ticks)
        if (packet.fov.isFinite()) {
            val fov = packet.fov.toDouble().coerceIn(
                ScriptCameraLensPacket.MIN_FOV.toDouble(),
                ScriptCameraLensPacket.MAX_FOV.toDouble(),
            )
            // Start from what is on screen right now: the lens if it is already zoomed, else vanilla's current FOV.
            fovFrom = when {
                fovActive && fovLast.isFinite() -> fovLast
                lastVanillaFov.isFinite() -> lastVanillaFov
                else -> fov
            }
            fovTarget = fov
            fovStartNanos = now
            fovDurationNanos = duration
            fovActive = true
            fovLast = fovFrom
        }
        if (packet.roll.isFinite()) {
            rollFrom = rollLast
            rollTarget = packet.roll.coerceIn(-ScriptCameraLensPacket.MAX_ROLL, ScriptCameraLensPacket.MAX_ROLL)
            rollStartNanos = now
            rollDurationNanos = duration
            rollActive = true
            rollLast = rollFrom
        }
        when (packet.obstacle) {
            ScriptCameraLensPacket.OBSTACLE_ON -> obstacleEnabled = true
            ScriptCameraLensPacket.OBSTACLE_OFF -> obstacleEnabled = false
        }
    }

    /**
     * Called once per frame from `ViewportEvent.ComputeFov` with vanilla's field of view. Null means "leave it alone";
     * otherwise this returns the lens value for the frame.
     */
    fun applyFov(vanillaFov: Double): Double? {
        lastVanillaFov = vanillaFov
        if (!fovActive) return null
        val progress = progressOf(fovStartNanos, fovDurationNanos)
        val target = if (fovTarget.isFinite()) fovTarget else vanillaFov
        val value = GlbCameraMath.lerp(fovFrom, target, GlbCameraMath.ease(progress))
        if (!fovTarget.isFinite() && progress >= 1.0) {
            fovActive = false
            fovLast = vanillaFov
            return null
        }
        fovLast = value
        return value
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
        } else if (attachId != ScriptCameraPacket.NO_ENTITY) {
            // Possession: the eye is the actor's eyes and the aim is its head direction, re-read every frame. The eye
            // is pushed forward along that direction so the actor's own model does not fill the frame.
            val target = Minecraft.getInstance().level?.getEntity(attachId)
            if (target == null || target.isRemoved) {
                // Unloaded or removed mid-shot: never leave the player staring at a frozen point.
                release()
                return null
            }
            val eye = target.getEyePosition(partialTick)
            val view = target.getViewVector(partialTick)
            toPosition = eye.add(view.scale(ATTACH_EYE_OFFSET))
            toLook = toPosition.add(view.scale(ATTACH_LOOK_AHEAD))
        } else if (frameIds.isNotEmpty()) {
            // Framing shot: follow the centroid, so actors walking or being shoved stay in the same shot.
            centroid(frameIds, partialTick)?.let { toLook = it }
        } else if (trackId != ScriptCameraPacket.NO_ENTITY) {
            Minecraft.getInstance().level?.getEntity(trackId)?.let { toLook = it.getEyePosition(partialTick) }
        }

        val progress = progress()
        if (resetting && progress >= 1.0) {
            release()
            return null
        }
        val eased = GlbCameraMath.ease(progress)
        var position = fromPosition.lerp(toPosition, eased)
        // Never let the glide put the camera inside a wall; a reset is exempt (it is heading back to vanilla). A
        // possessed shot is exempt too: the player->shot raycast would drag the camera back across the map.
        if (!resetting && attachId == ScriptCameraPacket.NO_ENTITY) position = avoidObstacles(player, position)
        val look = fromLook.lerp(toLook, eased)
        lastPosition = position
        lastLook = look
        val angles = GlbCameraMath.lookAngles(position.x, position.y, position.z, look.x, look.y, look.z)
        return Pose(position, angles[0].toFloat(), angles[1].toFloat(), rollValue())
    }

    /** Drops the shot and the lens; the camera returns to vanilla control on the next frame. */
    fun release() {
        active = false
        resetting = false
        trackId = ScriptCameraPacket.NO_ENTITY
        attachId = ScriptCameraPacket.NO_ENTITY
        frameIds = emptyList()
        durationNanos = 0L
        fovActive = false
        rollActive = false
        rollLast = 0f
        obstacleEnabled = false
        obstacleFraction = 1.0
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
    private fun progress(): Double = progressOf(startNanos, durationNanos)

    private fun progressOf(start: Long, duration: Long): Double {
        if (duration <= 0L) return 1.0
        return ((System.nanoTime() - start).toDouble() / duration).coerceIn(0.0, 1.0)
    }

    /** Fades FOV back to vanilla, roll back to level, and stops clipping — all over [ticks]. */
    private fun resetLens(ticks: Int) {
        val duration = durationOf(ticks)
        if (fovActive) {
            fovFrom = fovLast
            fovTarget = Double.NaN
            fovStartNanos = System.nanoTime()
            fovDurationNanos = duration
            if (duration <= 0L) fovActive = false
        }
        if (rollActive) {
            rollFrom = rollLast
            rollTarget = 0f
            rollStartNanos = System.nanoTime()
            rollDurationNanos = duration
            if (duration <= 0L) {
                rollActive = false
                rollLast = 0f
            }
        }
        obstacleEnabled = false
    }

    private fun rollValue(): Float {
        if (!rollActive) return 0f
        val progress = progressOf(rollStartNanos, rollDurationNanos)
        val value = rollFrom + (rollTarget - rollFrom) * GlbCameraMath.ease(progress).toFloat()
        rollLast = value
        // Reaching zero is the same whether it was asked for or is a reset; either way the lens can let go.
        if (progress >= 1.0 && rollTarget == 0f) {
            rollActive = false
            rollLast = 0f
            return 0f
        }
        return value
    }

    /**
     * Shortens the eye->[desired] segment so it stops short of the first block in the way, measured from the player's
     * own eye (the "camera operator"), not from the previous shot.
     *
     * Asymmetric on purpose: clipping snaps inward in the same frame (seeing through a wall is worse than a jump),
     * while opening up again eases out over ~0.4 s so walking past a corner does not pump the zoom.
     */
    private fun avoidObstacles(player: Player, desired: Vec3): Vec3 {
        val anchor = player.eyePosition
        val offset = desired.subtract(anchor)
        val distance = offset.length()
        val now = System.nanoTime()
        val deltaSeconds = ((now - obstacleLastNanos).toDouble() / 1_000_000_000.0).coerceIn(0.0, 0.25)
        obstacleLastNanos = now
        if (distance < MIN_SEGMENT) {
            obstacleFraction = 1.0
            return desired
        }
        val allowed = if (obstacleEnabled) clearFraction(player, anchor, offset, distance) else 1.0
        obstacleFraction = if (allowed < obstacleFraction) {
            allowed
        } else {
            (obstacleFraction + deltaSeconds * OBSTACLE_RECOVERY_PER_SECOND).coerceAtMost(allowed)
        }
        return anchor.add(offset.scale(obstacleFraction))
    }

    /** Fraction of the segment that is clear, from a small cross of probes around its axis (a point probe clips corners). */
    private fun clearFraction(player: Player, anchor: Vec3, offset: Vec3, distance: Double): Double {
        val direction = offset.scale(1.0 / distance)
        val reference = if (kotlin.math.abs(direction.y) > 0.99) Vec3(1.0, 0.0, 0.0) else Vec3(0.0, 1.0, 0.0)
        val side = direction.cross(reference).normalize()
        val up = side.cross(direction).normalize()
        val radius = CAMERA_RADIUS
        var clear = distance
        for (probe in arrayOf(Vec3.ZERO, side.scale(radius), side.scale(-radius), up.scale(radius), up.scale(-radius))) {
            val origin = anchor.add(probe)
            val hit = player.level().clip(
                ClipContext(origin, origin.add(offset), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player),
            )
            if (hit.type == HitResult.Type.MISS) continue
            // Project the hit back onto the axis: the per-probe offset must not count as extra clearance.
            val along = hit.location.subtract(anchor).dot(direction)
            clear = clear.coerceAtMost(along - OBSTACLE_MARGIN)
        }
        return (clear.coerceAtLeast(MIN_CLEARANCE) / distance).coerceIn(0.0, 1.0)
    }

    private fun resolveTrackedEye(packet: ScriptCameraPacket): Vec3? {
        if (packet.mode != ScriptCameraPacket.MODE_TRACK || packet.entityId == ScriptCameraPacket.NO_ENTITY) return null
        return Minecraft.getInstance().level?.getEntity(packet.entityId)?.eyePosition
    }

    /** Eye centroid of [ids], skipping actors that are gone; null when none is present (the shot keeps its last aim). */
    private fun centroid(ids: List<Int>, partialTick: Float): Vec3? {
        val level = Minecraft.getInstance().level ?: return null
        var x = 0.0
        var y = 0.0
        var z = 0.0
        var count = 0
        for (id in ids) {
            val entity = level.getEntity(id) ?: continue
            if (entity.isRemoved) continue
            val eye = entity.getEyePosition(partialTick)
            x += eye.x
            y += eye.y
            z += eye.z
            count++
        }
        return if (count == 0) null else Vec3(x / count, y / count, z / count)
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

    /** Probe cross radius: a little wider than the near plane, so corners still catch the camera. */
    private const val CAMERA_RADIUS = 0.3

    /** Stop this far short of the hit so the near plane never pokes through the surface. */
    private const val OBSTACLE_MARGIN = 0.25

    private const val MIN_CLEARANCE = 0.1

    /** Segments shorter than this are not worth a raycast (and have no stable axis). */
    private const val MIN_SEGMENT = 0.05

    /** Fraction of full extension regained per second once the path is clear. */
    private const val OBSTACLE_RECOVERY_PER_SECOND = 2.5

    /** A possessed eye sits this far in front of the actor's head so its own model does not fill the frame. */
    private const val ATTACH_EYE_OFFSET = 0.45

    /** The possessed shot aims at a point this far along the actor's head direction. */
    private const val ATTACH_LOOK_AHEAD = 4.0
}
