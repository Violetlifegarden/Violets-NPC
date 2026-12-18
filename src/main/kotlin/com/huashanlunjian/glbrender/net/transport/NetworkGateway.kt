package com.huashanlunjian.glbrender.net.transport

import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.Entity
import net.neoforged.neoforge.network.PacketDistributor

/**
 * Transport boundary for outgoing custom payloads in both directions (C2S and S2C).
 *
 * Isolates all direct calls to NeoForge's static [PacketDistributor] into [NeoForgeNetworkTransport],
 * allowing headless tests and diagnostic hooks to swap or intercept packet dispatch cleanly.
 */
interface NetworkTransport {
    fun sendToServer(payload: CustomPacketPayload)
    fun sendToPlayer(player: ServerPlayer, payload: CustomPacketPayload)
    fun sendToAllPlayers(payload: CustomPacketPayload)
    fun sendToPlayersTrackingEntity(entity: Entity, payload: CustomPacketPayload)
}

/** Production NeoForge transport — the single authoritative [PacketDistributor] call site in the mod. */
object NeoForgeNetworkTransport : NetworkTransport {
    override fun sendToServer(payload: CustomPacketPayload) {
        PacketDistributor.sendToServer(payload)
    }

    override fun sendToPlayer(player: ServerPlayer, payload: CustomPacketPayload) {
        PacketDistributor.sendToPlayer(player, payload)
    }

    override fun sendToAllPlayers(payload: CustomPacketPayload) {
        PacketDistributor.sendToAllPlayers(payload)
    }

    override fun sendToPlayersTrackingEntity(entity: Entity, payload: CustomPacketPayload) {
        PacketDistributor.sendToPlayersTrackingEntity(entity, payload)
    }
}

/**
 * Unified mod-wide network dispatch facade.
 *
 * All C2S screens, S2C services, world sync events, and stage transports send packets through [GlbNetwork]
 * instead of coupling directly to [PacketDistributor].
 */
object GlbNetwork {
    @Volatile
    var transport: NetworkTransport = NeoForgeNetworkTransport

    fun sendToServer(payload: CustomPacketPayload) {
        transport.sendToServer(payload)
    }

    fun sendToPlayer(player: ServerPlayer, payload: CustomPacketPayload) {
        transport.sendToPlayer(player, payload)
    }

    fun sendToAllPlayers(payload: CustomPacketPayload) {
        transport.sendToAllPlayers(payload)
    }

    fun sendToPlayersTrackingEntity(entity: Entity, payload: CustomPacketPayload) {
        transport.sendToPlayersTrackingEntity(entity, payload)
    }

    fun resetTransport() {
        transport = NeoForgeNetworkTransport
    }
}
