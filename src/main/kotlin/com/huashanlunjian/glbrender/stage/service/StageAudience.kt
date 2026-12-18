package com.huashanlunjian.glbrender.stage.service

import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.stage.model.CameraIntentSpec
import com.huashanlunjian.glbrender.stage.model.StageMath
import com.huashanlunjian.glbrender.stage.model.StagePerceptionSpec
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.player.Player

/**
 * Server-side camera and lens directing service for one viewing [Player].
 * Validates intents via [CameraIntentSpec] and dispatches them through [StageTransport].
 */
class CameraDirector(
    val player: Player,
    private val transportProvider: () -> StageTransport = { StageWorld.transport },
) {
    fun cameraTo(
        x: Double,
        y: Double,
        z: Double,
        lookX: Double,
        lookY: Double,
        lookZ: Double,
        ticks: Int = CameraIntentSpec.DEFAULT_TICKS,
    ) {
        val shot = CameraIntentSpec.fixed(x, y, z, lookX, lookY, lookZ, ticks) ?: return
        transportProvider().sendCameraShot(player, shot)
    }

    fun cameraTrack(actor: GlbNpc, ticks: Int = CameraIntentSpec.DEFAULT_TICKS) {
        if (actor.level() !== player.level()) return
        val eye = actor.eyePosition
        val shot = CameraIntentSpec.track(actor.id, eye.x, eye.y, eye.z, ticks) ?: return
        transportProvider().sendCameraShot(player, shot)
    }

    fun cameraAttach(actor: GlbNpc, ticks: Int = CameraIntentSpec.DEFAULT_TICKS) {
        if (actor.level() !== player.level() || actor.isRemoved) return
        val shot = CameraIntentSpec.attach(actor.id, ticks) ?: return
        transportProvider().sendCameraShot(player, shot)
    }

    fun cameraFrame(
        x: Double,
        y: Double,
        z: Double,
        actors: List<GlbNpc>,
        ticks: Int = CameraIntentSpec.DEFAULT_TICKS,
    ) {
        val ids = ArrayList<Int>(actors.size)
        for (actor in actors) {
            if (actor.level() !== player.level() || actor.isRemoved) continue
            ids += actor.id
            if (ids.size >= CameraIntentSpec.MAX_FOCUS) break
        }
        val shot = CameraIntentSpec.frame(x, y, z, ids, ticks) ?: return
        transportProvider().sendCameraShot(player, shot)
    }

    fun cameraReset(ticks: Int = CameraIntentSpec.DEFAULT_TICKS) {
        transportProvider().sendCameraShot(player, CameraIntentSpec.reset(ticks))
    }

    fun cameraFov(fov: Double, ticks: Int = CameraIntentSpec.DEFAULT_TICKS) {
        val lens = CameraIntentSpec.fov(fov, ticks) ?: return
        transportProvider().sendCameraLens(player, lens)
    }

    fun cameraRoll(degrees: Double, ticks: Int = CameraIntentSpec.DEFAULT_TICKS) {
        val lens = CameraIntentSpec.roll(degrees, ticks) ?: return
        transportProvider().sendCameraLens(player, lens)
    }

    fun cameraClip(enabled: Boolean) {
        transportProvider().sendCameraLens(player, CameraIntentSpec.obstacleAvoidance(enabled))
    }
}

/**
 * Server-side domain facade for one viewing player (audience / director).
 */
class StageAudience(
    val player: Player,
    transportProvider: () -> StageTransport = { StageWorld.transport },
) {
    val uuid: String get() = player.uuid.toString()
    val name: String get() = player.name.string
    val x: Double get() = player.x
    val y: Double get() = player.y
    val z: Double get() = player.z
    val health: Float get() = player.health
    val healthFraction: Double get() = StagePerceptionSpec.healthFraction(player.health, player.maxHealth)
    val yaw: Double get() = StageMath.wrapDegrees(player.yRot.toDouble())

    val camera = CameraDirector(player, transportProvider)

    fun sendMessage(text: String) {
        if (text.isNotBlank()) player.displayClientMessage(Component.literal(text), false)
    }
}
