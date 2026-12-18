package com.huashanlunjian.glbrender.stage.service

import com.huashanlunjian.glbrender.net.transport.GlbNetwork
import com.huashanlunjian.glbrender.npc.GlbNpc
import com.huashanlunjian.glbrender.npc.net.ScriptCameraLensPacket
import com.huashanlunjian.glbrender.npc.net.ScriptCameraPacket
import com.huashanlunjian.glbrender.npc.net.ScriptEffectPacket
import com.huashanlunjian.glbrender.stage.model.CameraIntentSpec
import com.huashanlunjian.glbrender.stage.model.CameraLensIntent
import com.huashanlunjian.glbrender.stage.model.CameraShot
import com.huashanlunjian.glbrender.stage.model.StageEffectCommand
import com.huashanlunjian.glbrender.stage.model.StageEffectSpec
import net.minecraft.core.particles.ParticleOptions
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.player.Player
import java.util.WeakHashMap

/** Outcome of resolving and emitting a server-side vanilla particle burst. */
enum class ParticleSpawnResult {
    SPAWNED,
    UNKNOWN,
    UNSUPPORTED_PARAMETERIZED,
    SKIPPED,
}

/**
 * Weakly-keyed once-per-(subject, key) diagnostic deduplication gate so repeated invalid stage requests
 * warn once instead of spamming logs or chat every tick.
 */
class StageDiagnosticGate<K : Any> {
    private val warned = WeakHashMap<K, MutableSet<String>>()

    /** Returns true only the first time ([subject], normalized [key]) is recorded. */
    fun shouldWarn(subject: K, key: String): Boolean {
        val seen = warned.getOrPut(subject) { HashSet() }
        return seen.add(key.trim().lowercase())
    }

    fun clear() {
        warned.clear()
    }
}

/**
 * Single authoritative mapping between S0 domain intents ([CameraShot], [CameraLensIntent], [StageEffectCommand])
 * and the wire packets ([ScriptCameraPacket], [ScriptCameraLensPacket], [ScriptEffectPacket]).
 */
object StagePacketMapper {
    fun toCameraPacket(shot: CameraShot): ScriptCameraPacket = when (shot) {
        is CameraShot.Fixed -> ScriptCameraPacket(
            mode = ScriptCameraPacket.MODE_SET,
            x = shot.eye.x,
            y = shot.eye.y,
            z = shot.eye.z,
            lookX = shot.lookAt.x,
            lookY = shot.lookAt.y,
            lookZ = shot.lookAt.z,
            entityId = ScriptCameraPacket.NO_ENTITY,
            ticks = CameraIntentSpec.clampTicks(shot.ticks),
        )
        is CameraShot.TrackEntity -> ScriptCameraPacket(
            mode = ScriptCameraPacket.MODE_TRACK,
            x = shot.initialLookAt.x,
            y = shot.initialLookAt.y,
            z = shot.initialLookAt.z,
            lookX = shot.initialLookAt.x,
            lookY = shot.initialLookAt.y,
            lookZ = shot.initialLookAt.z,
            entityId = shot.entityId,
            ticks = CameraIntentSpec.clampTicks(shot.ticks),
        )
        is CameraShot.AttachEntity -> ScriptCameraPacket(
            mode = ScriptCameraPacket.MODE_ATTACH,
            x = 0.0,
            y = 0.0,
            z = 0.0,
            lookX = 0.0,
            lookY = 0.0,
            lookZ = 0.0,
            entityId = shot.entityId,
            ticks = CameraIntentSpec.clampTicks(shot.ticks),
        )
        is CameraShot.FrameEntities -> ScriptCameraPacket(
            mode = ScriptCameraPacket.MODE_FRAME,
            x = shot.eye.x,
            y = shot.eye.y,
            z = shot.eye.z,
            lookX = 0.0,
            lookY = 0.0,
            lookZ = 0.0,
            entityId = ScriptCameraPacket.NO_ENTITY,
            ticks = CameraIntentSpec.clampTicks(shot.ticks),
            focusIds = shot.focusIds.take(CameraIntentSpec.MAX_FOCUS),
        )
        is CameraShot.Reset -> ScriptCameraPacket(
            mode = ScriptCameraPacket.MODE_RESET,
            x = 0.0,
            y = 0.0,
            z = 0.0,
            lookX = 0.0,
            lookY = 0.0,
            lookZ = 0.0,
            entityId = ScriptCameraPacket.NO_ENTITY,
            ticks = CameraIntentSpec.clampTicks(shot.ticks),
        )
    }

    fun fromCameraPacket(packet: ScriptCameraPacket): CameraShot? {
        val ticks = CameraIntentSpec.clampTicks(packet.ticks)
        return when (packet.mode) {
            ScriptCameraPacket.MODE_RESET -> CameraShot.Reset(ticks)
            ScriptCameraPacket.MODE_ATTACH -> CameraIntentSpec.attach(packet.entityId, ticks)
            ScriptCameraPacket.MODE_FRAME -> CameraIntentSpec.frame(
                packet.x, packet.y, packet.z, packet.focusIds, ticks,
            )
            ScriptCameraPacket.MODE_TRACK -> CameraIntentSpec.track(
                packet.entityId, packet.lookX, packet.lookY, packet.lookZ, ticks,
            )
            ScriptCameraPacket.MODE_SET -> CameraIntentSpec.fixed(
                packet.x, packet.y, packet.z, packet.lookX, packet.lookY, packet.lookZ, ticks,
            )
            else -> null
        }
    }

    fun toCameraLensPacket(lens: CameraLensIntent): ScriptCameraLensPacket = ScriptCameraLensPacket(
        fov = lens.fov?.coerceIn(CameraIntentSpec.MIN_FOV, CameraIntentSpec.MAX_FOV)
            ?: ScriptCameraLensPacket.FOV_UNCHANGED,
        roll = lens.roll?.coerceIn(-CameraIntentSpec.MAX_ROLL, CameraIntentSpec.MAX_ROLL)
            ?: ScriptCameraLensPacket.ROLL_UNCHANGED,
        obstacle = when (lens.obstacleAvoidance) {
            true -> ScriptCameraLensPacket.OBSTACLE_ON
            false -> ScriptCameraLensPacket.OBSTACLE_OFF
            null -> ScriptCameraLensPacket.OBSTACLE_UNCHANGED
        },
        ticks = CameraIntentSpec.clampTicks(lens.ticks),
    )

    fun fromCameraLensPacket(packet: ScriptCameraLensPacket): CameraLensIntent = CameraLensIntent(
        fov = packet.fov.takeIf { it.isFinite() }?.coerceIn(CameraIntentSpec.MIN_FOV, CameraIntentSpec.MAX_FOV),
        roll = packet.roll.takeIf { it.isFinite() }?.coerceIn(-CameraIntentSpec.MAX_ROLL, CameraIntentSpec.MAX_ROLL),
        obstacleAvoidance = when (packet.obstacle) {
            ScriptCameraLensPacket.OBSTACLE_ON -> true
            ScriptCameraLensPacket.OBSTACLE_OFF -> false
            else -> null
        },
        ticks = CameraIntentSpec.clampTicks(packet.ticks),
    )

    fun toEffectPacket(entityId: Int, command: StageEffectCommand): ScriptEffectPacket? = when (command) {
        is StageEffectCommand.Flash -> ScriptEffectPacket(
            entityId = entityId,
            kind = ScriptEffectPacket.KIND_FLASH,
            color = command.rgb and 0xFFFFFF,
            text = "",
            ticks = StageEffectSpec.clampTicks(command.ticks),
        )
        is StageEffectCommand.Bubble -> ScriptEffectPacket(
            entityId = entityId,
            kind = ScriptEffectPacket.KIND_BUBBLE,
            color = 0,
            text = command.text.take(StageEffectSpec.MAX_BUBBLE_TEXT),
            ticks = StageEffectSpec.clampTicks(command.ticks),
        )
        is StageEffectCommand.Particles -> null
    }

    fun fromEffectPacket(packet: ScriptEffectPacket): StageEffectCommand? = when (packet.kind) {
        ScriptEffectPacket.KIND_FLASH -> StageEffectSpec.flash(packet.color, packet.ticks)
        ScriptEffectPacket.KIND_BUBBLE -> StageEffectSpec.bubble(packet.text, packet.ticks)
        else -> null
    }
}

/**
 * Abstraction over server->client packet dispatch, particle emission, and nearby diagnostic notifications.
 * Decouples [StageActor] and [StageAudience] from NeoForge's static [PacketDistributor] and registries.
 */
interface StageTransport {
    fun sendCameraShot(player: Player, shot: CameraShot)
    fun sendCameraLens(player: Player, lens: CameraLensIntent)
    fun sendActorEffect(npc: GlbNpc, command: StageEffectCommand)
    fun spawnParticles(npc: GlbNpc, command: StageEffectCommand.Particles): ParticleSpawnResult
    fun notifyNearby(npc: GlbNpc, message: String)
}

/** Production Minecraft / NeoForge implementation of [StageTransport]. */
object MinecraftStageTransport : StageTransport {
    private const val DIAGNOSTIC_RANGE_SQR = 16.0 * 16.0

    override fun sendCameraShot(player: Player, shot: CameraShot) {
        val serverPlayer = player as? ServerPlayer ?: return
        GlbNetwork.sendToPlayer(serverPlayer, StagePacketMapper.toCameraPacket(shot))
    }

    override fun sendCameraLens(player: Player, lens: CameraLensIntent) {
        val serverPlayer = player as? ServerPlayer ?: return
        if (lens.isEmpty) return
        GlbNetwork.sendToPlayer(serverPlayer, StagePacketMapper.toCameraLensPacket(lens))
    }

    override fun sendActorEffect(npc: GlbNpc, command: StageEffectCommand) {
        val packet = StagePacketMapper.toEffectPacket(npc.id, command) ?: return
        GlbNetwork.sendToPlayersTrackingEntity(npc, packet)
    }

    override fun spawnParticles(npc: GlbNpc, command: StageEffectCommand.Particles): ParticleSpawnResult {
        val serverLevel = npc.level() as? ServerLevel ?: return ParticleSpawnResult.SKIPPED
        val id = ResourceLocation.tryParse(command.particleId)
        val type = id?.let { BuiltInRegistries.PARTICLE_TYPE.get(it) }
            ?: return ParticleSpawnResult.UNKNOWN
        if (type !is ParticleOptions) return ParticleSpawnResult.UNSUPPORTED_PARAMETERIZED
        serverLevel.sendParticles(
            type,
            npc.x,
            npc.y + npc.bbHeight * 0.5,
            npc.z,
            command.count,
            command.spread,
            command.spread,
            command.spread,
            command.speed,
        )
        return ParticleSpawnResult.SPAWNED
    }

    override fun notifyNearby(npc: GlbNpc, message: String) {
        if (message.isBlank()) return
        val component = Component.literal(message)
        for (player in npc.level().players()) {
            if (player.distanceToSqr(npc) <= DIAGNOSTIC_RANGE_SQR) {
                player.displayClientMessage(component, false)
            }
        }
    }
}
