package com.huashanlunjian.glbrender.net.transport

import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.ResourceLocation
import net.neoforged.bus.api.EventPriority
import net.neoforged.bus.api.IEventBus
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent
import net.neoforged.neoforge.network.handling.IPayloadContext
import net.neoforged.neoforge.network.registration.PayloadRegistrar
import java.util.Collections
import java.util.function.Consumer

/** Network direction for a registered custom payload. */
enum class PacketFlow {
    SERVERBOUND,
    CLIENTBOUND,
}

/** Declarative registration descriptor for one custom packet payload. */
class PayloadEntry<T : CustomPacketPayload>(
    val flow: PacketFlow,
    val type: CustomPacketPayload.Type<T>,
    val codec: StreamCodec<RegistryFriendlyByteBuf, T>,
    val handler: (T, IPayloadContext) -> Unit,
) {
    val id: ResourceLocation
        get() = type.id()

    fun installInto(registrar: PayloadRegistrar) {
        when (flow) {
            PacketFlow.SERVERBOUND -> registrar.playToServer(type, codec) { packet, context -> handler(packet, context) }
            PacketFlow.CLIENTBOUND -> registrar.playToClient(type, codec) { packet, context -> handler(packet, context) }
        }
    }
}

/**
 * Extensible, declarative payload registry with duplicate-ID detection and idempotent module installation.
 *
 * Feature modules register their own C2S/S2C payloads via [registerModule] without modifying any central switch
 * or hardcoded packet list. At mod bootstrap, [bind] hooks `RegisterPayloadHandlersEvent` once and installs all
 * registered entries under [protocolVersion].
 */
open class PayloadRegistry(
    val protocolVersion: String = DEFAULT_PROTOCOL_VERSION,
) {
    private val lock = Any()
    private val registeredModules = LinkedHashSet<String>()
    private val byId = LinkedHashMap<ResourceLocation, PayloadEntry<*>>()
    private val boundBuses = Collections.newSetFromMap(java.util.IdentityHashMap<IEventBus, Boolean>())

    /**
     * Installs [installer] once under [moduleId]. Returns true if newly registered, false if [moduleId] was
     * already registered.
     */
    fun registerModule(moduleId: String, installer: (PayloadRegistry) -> Unit): Boolean {
        val key = moduleId.trim()
        require(key.isNotEmpty()) { "Payload module id must not be blank" }
        synchronized(lock) {
            if (!registeredModules.add(key)) return false
            try {
                installer(this)
            } catch (t: Throwable) {
                registeredModules.remove(key)
                throw t
            }
            return true
        }
    }

    fun <T : CustomPacketPayload> registerServerbound(
        type: CustomPacketPayload.Type<T>,
        codec: StreamCodec<RegistryFriendlyByteBuf, T>,
        handler: (T, IPayloadContext) -> Unit,
    ): PayloadEntry<T> = register(PayloadEntry(PacketFlow.SERVERBOUND, type, codec, handler))

    fun <T : CustomPacketPayload> registerClientbound(
        type: CustomPacketPayload.Type<T>,
        codec: StreamCodec<RegistryFriendlyByteBuf, T>,
        handler: (T, IPayloadContext) -> Unit,
    ): PayloadEntry<T> = register(PayloadEntry(PacketFlow.CLIENTBOUND, type, codec, handler))

    private fun <T : CustomPacketPayload> register(entry: PayloadEntry<T>): PayloadEntry<T> {
        synchronized(lock) {
            val existing = byId[entry.id]
            require(existing == null) {
                "Duplicate payload id registered: ${entry.id} (existing=${existing?.flow}, new=${entry.flow})"
            }
            byId[entry.id] = entry
            return entry
        }
    }

    fun entries(): List<PayloadEntry<*>> = synchronized(lock) { byId.values.toList() }

    fun entries(flow: PacketFlow): List<PayloadEntry<*>> =
        synchronized(lock) { byId.values.filter { it.flow == flow } }

    fun entry(id: ResourceLocation): PayloadEntry<*>? = synchronized(lock) { byId[id] }

    fun moduleIds(): Set<String> = synchronized(lock) { registeredModules.toSet() }

    fun installAll(registrar: PayloadRegistrar) {
        for (entry in entries()) {
            entry.installInto(registrar)
        }
    }

    /** Idempotently binds this registry onto NeoForge's mod event bus. */
    fun bind(bus: IEventBus) {
        synchronized(lock) {
            if (!boundBuses.add(bus)) return
        }
        bus.addListener(
            EventPriority.NORMAL,
            RegisterPayloadHandlersEvent::class.java,
            Consumer { event ->
                installAll(event.registrar(protocolVersion))
            },
        )
    }

    companion object {
        /** v2 adds script routing to set_script and a runtime controller entity-data slot. */
        const val DEFAULT_PROTOCOL_VERSION = "2"
    }
}

/** Client and server must agree on the editor wire format. */
object GlbPayloadRegistry : PayloadRegistry(DEFAULT_PROTOCOL_VERSION)
