@file:Suppress("DEPRECATION")

package com.huashanlunjian.glbrender.tools

import com.huashanlunjian.glbrender.client.npc.world.GlbNpcWorldCache
import com.huashanlunjian.glbrender.net.bridge.ClientBridgeEvent
import com.huashanlunjian.glbrender.net.bridge.ClientEventDispatcher
import com.huashanlunjian.glbrender.net.bridge.ClientNetEvent
import com.huashanlunjian.glbrender.net.bridge.ClientUiEvent
import com.huashanlunjian.glbrender.net.core.EditAuthResult
import com.huashanlunjian.glbrender.net.core.EditSessionRegistry
import com.huashanlunjian.glbrender.net.core.TypedEventBus
import com.huashanlunjian.glbrender.net.core.VersionedChangeNotifier
import com.huashanlunjian.glbrender.net.transport.GlbNetwork
import com.huashanlunjian.glbrender.net.transport.NeoForgeNetworkTransport
import com.huashanlunjian.glbrender.net.transport.NetworkTransport
import com.huashanlunjian.glbrender.net.transport.PacketFlow
import com.huashanlunjian.glbrender.net.transport.PayloadRegistry
import com.huashanlunjian.glbrender.npc.GlbNpcAdvanced
import com.huashanlunjian.glbrender.npc.GlbNpcAi
import com.huashanlunjian.glbrender.npc.GlbNpcClientHooks
import com.huashanlunjian.glbrender.npc.GlbNpcStats
import com.huashanlunjian.glbrender.npc.data.NpcScriptData
import com.huashanlunjian.glbrender.npc.net.GlbRenderNetwork
import com.huashanlunjian.glbrender.npc.net.RequestScriptConsolePacket
import com.huashanlunjian.glbrender.npc.net.ScriptCameraLensPacket
import com.huashanlunjian.glbrender.npc.net.ScriptCameraPacket
import com.huashanlunjian.glbrender.npc.net.ScriptEffectPacket
import com.huashanlunjian.glbrender.npc.net.SetAdvancedPacket
import com.huashanlunjian.glbrender.npc.net.SetAiPacket
import com.huashanlunjian.glbrender.npc.net.SetConfigPacket
import com.huashanlunjian.glbrender.npc.net.SetModelPacket
import com.huashanlunjian.glbrender.npc.net.SetScriptPacket
import com.huashanlunjian.glbrender.npc.net.SetStatsPacket
import com.huashanlunjian.glbrender.npc.net.SetWorldSectionPacket
import com.huashanlunjian.glbrender.npc.net.SyncScriptConsolePacket
import com.huashanlunjian.glbrender.npc.net.SyncWorldDataPacket
import com.huashanlunjian.glbrender.npc.script.GlbScriptConsoleSection
import com.huashanlunjian.glbrender.npc.script.GlbScriptConsoleSnapshot
import com.huashanlunjian.glbrender.npc.world.GlbDialogDef
import com.huashanlunjian.glbrender.npc.world.GlbFaction
import com.huashanlunjian.glbrender.npc.world.GlbNpcWorldData
import com.huashanlunjian.glbrender.npc.world.GlbTransportLocation
import io.netty.buffer.Unpooled
import net.minecraft.core.RegistryAccess
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.chat.Component
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.Entity
import net.neoforged.neoforge.network.connection.ConnectionType
import net.neoforged.neoforge.network.handling.IPayloadContext
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicLong

/**
 * Headless self-test covering Phase 4 (P0–P4) networking, client event bridge, edit session security,
 * wire-format codec round-trips for all 13 built-in payloads, and static architecture boundaries.
 */
fun main(args: Array<String>) {
    val projectDir = Path.of(args.firstOrNull() ?: ".").toAbsolutePath().normalize()
    val suites = listOf(
        "P0 TypedEventBus (priority, global, re-entrant unsubscribe, fault isolation)" to ::testTypedEventBus,
        "P0 EditSessionRegistry (auth matrix, disconnect, dimension change, entity removal)" to ::testEditSessionRegistry,
        "P0/P4 VersionedChangeNotifier & GlbNpcWorldCache subscriptions" to ::testWorldCacheSubscriptions,
        "P1 ClientEventDispatcher & GlbNpcClientHooks compatibility bridge" to ::testClientBridgeAndLegacyHooks,
        "P2 PayloadRegistry modules, 13-packet manifest & GlbNetwork gateway" to ::testPayloadRegistryAndGateway,
        "P3 Wire codec round-trips (all 13 packets) & malformed S2C guards" to ::testWireCodecsAndGuards,
        "Static architecture boundary enforcement" to { testStaticArchitectureBoundaries(projectDir) },
    )
    var passed = 0
    for ((name, suite) in suites) {
        suite()
        passed++
        println("[PASS] $name")
    }
    println("NetSelfTest: $passed/${suites.size} suites PASS")
}

// ---- Suite 1: P0 TypedEventBus ----

private sealed interface SampleEvent {
    data class Alpha(val value: Int) : SampleEvent
    data class Beta(val label: String) : SampleEvent
}

private fun testTypedEventBus() {
    val errors = ArrayList<String>()
    val bus = TypedEventBus<SampleEvent> { event, error ->
        errors += "${event::class.java.simpleName}:${error.message}"
    }

    val order = ArrayList<String>()
    val subLate = bus.subscribe<SampleEvent.Alpha>(priority = 10) { order += "late:${it.value}" }
    val subFirst = bus.subscribe<SampleEvent.Alpha>(priority = -5) { order += "first:${it.value}" }
    val subMidA = bus.subscribe<SampleEvent.Alpha>(priority = 0) { order += "midA:${it.value}" }
    val subGlobal = bus.subscribeAll(priority = 0) { order += "global:${it::class.java.simpleName}" }
    val subMidB = bus.subscribe<SampleEvent.Alpha>(priority = 0) { order += "midB:${it.value}" }
    bus.subscribe<SampleEvent.Beta>(priority = 0) { order += "beta:${it.label}" }

    check(bus.hasSubscribers<SampleEvent.Alpha>())
    check(bus.subscriberCount(SampleEvent.Alpha::class.java) == 4)
    check(bus.globalSubscriberCount() == 1)

    val count = bus.publish(SampleEvent.Alpha(7))
    check(count == 5) { "expected 5 invocations, got $count" }
    check(order == listOf("first:7", "midA:7", "global:Alpha", "midB:7", "late:7")) {
        "unexpected priority/FIFO ordering: $order"
    }

    // Re-entrant + idempotent unsubscribe
    order.clear()
    lateinit var selfSub: com.huashanlunjian.glbrender.net.core.Subscription
    selfSub = bus.subscribe<SampleEvent.Beta>(priority = -1) {
        order += "once:${it.label}"
        selfSub.unsubscribe()
        selfSub.unsubscribe()
    }
    bus.publish(SampleEvent.Beta("hi"))
    bus.publish(SampleEvent.Beta("again"))
    check(order == listOf("once:hi", "global:Beta", "beta:hi", "global:Beta", "beta:again")) {
        "re-entrant unsubscribe failed: $order"
    }

    // Fault isolation: throwing listener must not block subsequent subscribers
    order.clear()
    val throwingSub = bus.subscribe<SampleEvent.Alpha>(priority = -10) { error("boom") }
    bus.publish(SampleEvent.Alpha(99))
    check(errors == listOf("Alpha:boom")) { "expected error captured: $errors" }
    check("first:99" in order && "late:99" in order) { "subsequent listeners blocked after fault: $order" }

    // Cleanup checks
    throwingSub.unsubscribe()
    subFirst.unsubscribe()
    subMidA.unsubscribe()
    subMidB.unsubscribe()
    subLate.unsubscribe()
    subGlobal.unsubscribe()
    check(!bus.hasSubscribers<SampleEvent.Alpha>())
    check(bus.publish(SampleEvent.Alpha(1)) == 0)
    bus.clear()
    check(!bus.hasSubscribers<SampleEvent.Beta>())
}

// ---- Suite 2: P0 EditSessionRegistry ----

private fun testEditSessionRegistry() {
    val clock = AtomicLong(1000L)
    val reg = EditSessionRegistry { clock.get() }
    val alice = UUID.randomUUID()
    val bob = UUID.randomUUID()
    val overworld = "minecraft:overworld"
    val nether = "minecraft:the_nether"

    // No session initially
    check(reg.authorize(alice, 10, overworld, entityAlive = true, withinReach = true) == EditAuthResult.NO_SESSION)

    val s1 = reg.open(alice, 10, overworld)
    check(s1.openedAtMillis == 1000L && reg.activeCount() == 1)

    // Full authorization matrix
    check(reg.authorize(alice, 10, overworld, entityAlive = true, withinReach = true) == EditAuthResult.ALLOWED)
    check(reg.authorize(alice, 10, nether, entityAlive = true, withinReach = true) == EditAuthResult.WRONG_DIMENSION)
    check(reg.authorize(alice, 11, overworld, entityAlive = true, withinReach = true) == EditAuthResult.WRONG_ENTITY)
    check(reg.authorize(alice, 10, overworld, entityAlive = false, withinReach = true) == EditAuthResult.ENTITY_REMOVED)
    check(reg.authorize(alice, 10, overworld, entityAlive = true, withinReach = false) == EditAuthResult.OUT_OF_REACH)

    // Opening another entity replaces previous session; closeIfMatching refuses stale id
    clock.set(2000L)
    val s2 = reg.open(alice, 20, overworld)
    check(s2.entityId == 20 && s2.openedAtMillis == 2000L)
    check(!reg.closeIfMatching(alice, 10))
    check(reg.activeSession(alice)?.entityId == 20)
    check(reg.closeIfMatching(alice, 20))
    check(reg.activeSession(alice) == null)

    // Dimension change cleanup (same dimension keeps session; different dimension drops it)
    reg.open(alice, 30, overworld)
    check(reg.onPlayerChangeDimension(alice, overworld) == null)
    check(reg.activeSession(alice)?.entityId == 30)
    check(reg.onPlayerChangeDimension(alice, nether)?.entityId == 30)
    check(reg.activeSession(alice) == null)

    // Disconnect cleanup
    reg.open(alice, 40, overworld)
    check(reg.onPlayerDisconnect(alice)?.entityId == 40)
    check(reg.activeSession(alice) == null)

    // Entity removal cleans every viewer in matching dimension without disturbing others
    reg.open(alice, 50, overworld)
    reg.open(bob, 50, overworld)
    val charlie = UUID.randomUUID()
    reg.open(charlie, 50, nether)
    check(reg.onEntityRemoved(50, overworld) == 2)
    check(reg.activeSession(alice) == null && reg.activeSession(bob) == null)
    check(reg.activeSession(charlie)?.dimensionId == nether)
    check(reg.onEntityRemoved(50, null) == 1)
    check(reg.activeCount() == 0)
}

// ---- Suite 3: VersionedChangeNotifier & GlbNpcWorldCache ----

private fun testWorldCacheSubscriptions() {
    val errors = ArrayList<String>()
    val notifier = VersionedChangeNotifier<String> { errors += (it.message ?: "err") }
    check(notifier.version == 0L)

    val seen = ArrayList<String>()
    val bad = notifier.subscribe { _, _ -> error("bad-listener") }
    val good = notifier.subscribe { value, ver -> seen += "$ver:$value" }

    val v1 = notifier.notifyChanged("first")
    check(v1 == 1L && notifier.version == 1L)
    check(errors == listOf("bad-listener"))
    check(seen == listOf("1:first"))

    bad.unsubscribe()
    good.unsubscribe()
    good.unsubscribe()
    check(notifier.subscriberCount() == 0)

    // GlbNpcWorldCache reactive subscription
    val updates = ArrayList<Pair<Long, Int>>()
    val sub = GlbNpcWorldCache.subscribe { data, version ->
        updates += version to data.factions().size
    }
    try {
        val sample = GlbNpcWorldData()
        sample.replaceSection(
            GlbNpcWorldData.SECTION_FACTIONS,
            GlbNpcWorldData.entriesTag(listOf(GlbFaction(1, "Guard", 0x112233).toTag())),
        )
        sample.replaceSection(
            GlbNpcWorldData.SECTION_DIALOGS,
            GlbNpcWorldData.entriesTag(listOf(GlbDialogDef(1, "Intro", mutableListOf("Hello")).toTag())),
        )
        sample.replaceSection(
            GlbNpcWorldData.SECTION_LINKED,
            GlbNpcWorldData.stringsTag(listOf("Soyo")),
        )
        sample.replaceSection(
            GlbNpcWorldData.SECTION_TRANSPORT,
            GlbNpcWorldData.entriesTag(listOf(GlbTransportLocation(1, "Plaza", "minecraft:overworld", 1.0, 64.0, 2.0).toTag())),
        )

        val verApplied = GlbNpcWorldCache.apply(sample.snapshot())
        check(GlbNpcWorldCache.version() == verApplied)
        check(GlbNpcWorldCache.faction(1)?.name == "Guard")
        check(GlbNpcWorldCache.dialog(1)?.title == "Intro")
        check(GlbNpcWorldCache.linkedNames() == listOf("Soyo"))
        check(GlbNpcWorldCache.transport().single().name == "Plaza")

        val verCleared = GlbNpcWorldCache.clear()
        check(verCleared == verApplied + 1L)
        check(GlbNpcWorldCache.factions().isEmpty())
        check(updates == listOf(verApplied to 1, verCleared to 0)) { "unexpected cache updates: $updates" }
    } finally {
        sub.unsubscribe()
    }
}

// ---- Suite 4: P1 ClientEventDispatcher & GlbNpcClientHooks compat ----

private data class CustomExtensionClientEvent(val code: String) : ClientBridgeEvent

private fun testClientBridgeAndLegacyHooks() {
    ClientEventDispatcher.clear()
    try {
        // Custom third-party ClientBridgeEvent works on the same dispatcher
        val customSeen = ArrayList<String>()
        val customSub = ClientEventDispatcher.subscribe<CustomExtensionClientEvent> { customSeen += it.code }
        ClientEventDispatcher.publish(CustomExtensionClientEvent("ext-ok"))
        check(customSeen == listOf("ext-ok"))
        customSub.unsubscribe()

        // Legacy GlbNpcClientHooks properties transparently bridge to ClientEventDispatcher
        val hits = ArrayList<String>()
        GlbNpcClientHooks.openDialog = { name, lines -> hits += "dialog:${name.string}:${lines.size}" }
        GlbNpcClientHooks.openDialogChooser = { name, ids, fb -> hits += "chooser:${name.string}:${ids.size}:${fb.size}" }
        GlbNpcClientHooks.applyWorldData = { tag -> hits += "world:${tag.getInt("k")}" }
        GlbNpcClientHooks.applyScriptConsole = { pkt -> hits += "console:${pkt.entityId}:${pkt.snapshot.ownName}" }
        GlbNpcClientHooks.applyCamera = { pkt -> hits += "cam:${pkt.mode}" }
        GlbNpcClientHooks.applyCameraLens = { pkt -> hits += "lens:${pkt.obstacle}" }
        GlbNpcClientHooks.applyEffect = { pkt -> hits += "fx:${pkt.kind}:${pkt.entityId}" }

        // Coexists cleanly with a direct dispatcher subscriber
        val directSub = ClientEventDispatcher.subscribe<ClientNetEvent.CameraShotReceived> {
            hits += "direct-cam:${it.packet.mode}"
        }

        ClientEventDispatcher.publish(ClientUiEvent.OpenDialog(Component.literal("Tomori"), listOf("a", "b")))
        ClientEventDispatcher.publish(ClientUiEvent.OpenDialogChooser(Component.literal("Anon"), listOf(1, 2), listOf("fb")))
        ClientEventDispatcher.publish(ClientNetEvent.WorldDataSynced(CompoundTag().apply { putInt("k", 42) }))
        ClientEventDispatcher.publish(
            ClientNetEvent.ScriptConsoleSynced(7, GlbScriptConsoleSnapshot(true, false, "npc", listOf("ok"), emptyList())),
        )
        ClientEventDispatcher.publish(
            ClientNetEvent.CameraShotReceived(ScriptCameraPacket(ScriptCameraPacket.MODE_RESET, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, -1, 5)),
        )
        ClientEventDispatcher.publish(
            ClientNetEvent.CameraLensReceived(ScriptCameraLensPacket(70f, 0f, ScriptCameraLensPacket.OBSTACLE_ON, 10)),
        )
        ClientEventDispatcher.publish(
            ClientNetEvent.StageEffectReceived(ScriptEffectPacket(9, ScriptEffectPacket.KIND_FLASH, 0xFF0000, "", 20)),
        )

        check(
            hits == listOf(
                "dialog:Tomori:2",
                "chooser:Anon:2:1",
                "world:42",
                "console:7:npc",
                "cam:2",
                "direct-cam:2",
                "lens:1",
                "fx:0:9",
            ),
        ) { "bridge/legacy mismatch: $hits" }

        // Replacing a legacy hook unsubscribes the previous slot without duplicating
        hits.clear()
        GlbNpcClientHooks.applyEffect = { pkt -> hits += "fx2:${pkt.entityId}" }
        ClientEventDispatcher.publish(
            ClientNetEvent.StageEffectReceived(ScriptEffectPacket(12, ScriptEffectPacket.KIND_FLASH, 0x00FF00, "", 10)),
        )
        check(hits == listOf("fx2:12")) { "legacy hook replacement leaked old listener: $hits" }

        // Setting all legacy hooks to null leaves zero subscriptions
        directSub.unsubscribe()
        GlbNpcClientHooks.openDialog = null
        GlbNpcClientHooks.openDialogChooser = null
        GlbNpcClientHooks.applyWorldData = null
        GlbNpcClientHooks.applyScriptConsole = null
        GlbNpcClientHooks.applyCamera = null
        GlbNpcClientHooks.applyCameraLens = null
        GlbNpcClientHooks.applyEffect = null
        check(!ClientEventDispatcher.hasSubscribers<ClientUiEvent.OpenDialog>())
        check(!ClientEventDispatcher.hasSubscribers<ClientNetEvent.CameraShotReceived>())
        check(!ClientEventDispatcher.hasSubscribers<ClientNetEvent.StageEffectReceived>())
    } finally {
        ClientEventDispatcher.clear()
    }
}

// ---- Suite 5: P2 PayloadRegistry & GlbNetwork gateway ----

private data class DummyPayload(val value: Int) : CustomPacketPayload {
    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        val TYPE: CustomPacketPayload.Type<DummyPayload> =
            CustomPacketPayload.Type(ResourceLocation.fromNamespaceAndPath("glbrender", "test_dummy"))
        val CODEC: StreamCodec<RegistryFriendlyByteBuf, DummyPayload> = StreamCodec.of(
            { buf, p -> buf.writeVarInt(p.value) },
            { buf -> DummyPayload(buf.readVarInt()) },
        )
    }
}

private fun testPayloadRegistryAndGateway() {
    val registry = PayloadRegistry()
    check(registry.protocolVersion == "2") { "Script assignments require the v2 editor protocol" }

    GlbRenderNetwork.registerBuiltinPayloads(registry)
    // Idempotent re-registration must not duplicate
    GlbRenderNetwork.registerBuiltinPayloads(registry)

    check(
        registry.moduleIds() == setOf(
            GlbRenderNetwork.MODULE_NPC_EDITOR,
            GlbRenderNetwork.MODULE_SCRIPT_CONSOLE,
            GlbRenderNetwork.MODULE_WORLD_DATA,
            GlbRenderNetwork.MODULE_STAGE,
        ),
    ) { "unexpected module set: ${registry.moduleIds()}" }

    val expectedServerbound = setOf(
        "glbrender:set_model",
        "glbrender:set_config",
        "glbrender:set_stats",
        "glbrender:set_ai",
        "glbrender:set_advanced",
        "glbrender:set_script",
        "glbrender:request_script_console",
        "glbrender:set_world_section",
    )
    val expectedClientbound = setOf(
        "glbrender:sync_script_console",
        "glbrender:sync_world_data",
        "glbrender:script_camera",
        "glbrender:script_camera_lens",
        "glbrender:script_effect",
    )
    val actualServerbound = registry.entries(PacketFlow.SERVERBOUND).map { it.id.toString() }.toSet()
    val actualClientbound = registry.entries(PacketFlow.CLIENTBOUND).map { it.id.toString() }.toSet()

    check(registry.entries().size == 13) { "expected 13 built-in payloads, got ${registry.entries().size}" }
    check(actualServerbound == expectedServerbound) { "serverbound mismatch: $actualServerbound" }
    check(actualClientbound == expectedClientbound) { "clientbound mismatch: $actualClientbound" }

    // Extensibility: registering a custom module adds a 14th payload; duplicate ID is rejected
    check(registry.registerModule("custom_ext") { it.registerServerbound(DummyPayload.TYPE, DummyPayload.CODEC) { _, _ -> } })
    check(!registry.registerModule("custom_ext") { error("should not run twice") })
    check(registry.entries().size == 14)

    var duplicateRejected = false
    try {
        registry.registerModule("conflicting_ext") {
            it.registerClientbound(DummyPayload.TYPE, DummyPayload.CODEC) { _, _ -> }
        }
    } catch (_: IllegalArgumentException) {
        duplicateRejected = true
    }
    check(duplicateRejected) { "duplicate payload ID must be rejected" }
    check("conflicting_ext" !in registry.moduleIds()) { "failed module must roll back module id" }

    // GlbNetwork swappable transport test
    val sentServer = ArrayList<CustomPacketPayload>()
    val sentAll = ArrayList<CustomPacketPayload>()
    val fakeTransport = object : NetworkTransport {
        override fun sendToServer(payload: CustomPacketPayload) { sentServer += payload }
        override fun sendToPlayer(player: ServerPlayer, payload: CustomPacketPayload) {}
        override fun sendToAllPlayers(payload: CustomPacketPayload) { sentAll += payload }
        override fun sendToPlayersTrackingEntity(entity: Entity, payload: CustomPacketPayload) {}
    }
    try {
        GlbNetwork.transport = fakeTransport
        val p1 = SetModelPacket(5, "soyo")
        val p2 = SyncWorldDataPacket(CompoundTag())
        GlbNetwork.sendToServer(p1)
        GlbNetwork.sendToAllPlayers(p2)
        check(sentServer == listOf(p1))
        check(sentAll == listOf(p2))
    } finally {
        GlbNetwork.resetTransport()
    }
    check(GlbNetwork.transport === NeoForgeNetworkTransport)
}

// ---- Suite 6: Wire codec round-trips for all 13 built-in payloads & S2C guards ----

private fun <T : CustomPacketPayload> roundTrip(
    codec: StreamCodec<RegistryFriendlyByteBuf, T>,
    packet: T,
): T {
    val raw = Unpooled.buffer()
    try {
        val buf = RegistryFriendlyByteBuf(raw, RegistryAccess.EMPTY, ConnectionType.NEOFORGE)
        codec.encode(buf, packet)
        val decoded = codec.decode(buf)
        check(buf.readableBytes() == 0) { "unread trailing bytes for ${packet.type().id()}: ${buf.readableBytes()}" }
        return decoded
    } finally {
        raw.release()
    }
}

private fun immediatePayloadContext(): IPayloadContext = Proxy.newProxyInstance(
    IPayloadContext::class.java.classLoader,
    arrayOf(IPayloadContext::class.java),
) { _, method, args ->
    when (method.name) {
        "enqueueWork" -> {
            val work = args?.firstOrNull()
            if (work is Runnable) {
                work.run()
                CompletableFuture.completedFuture<Void?>(null)
            } else {
                CompletableFuture.completedFuture(null)
            }
        }
        else -> null
    }
} as IPayloadContext

private fun testWireCodecsAndGuards() {
    // 1. SetModelPacket
    val m = SetModelPacket(17, "anon")
    check(roundTrip(SetModelPacket.STREAM_CODEC, m) == m)

    // 2. SetConfigPacket (including NaN inherit values)
    val cfg = SetConfigPacket(
        entityId = 23,
        scale = Float.NaN,
        yawOffset = 180f,
        groundOffsetY = -0.25f,
        wander = true,
        followOwner = false,
        sit = true,
        lookPlayer = false,
        profession = 2,
        onAttack = 1,
        name = "千早爱音",
        maxHealth = 40f,
        glowing = true,
        tint = 0xFF112233.toInt(),
        dialogs = "Hi|Bye",
        clip = "Wave",
        materialMode = 1,
        dropChances = "100|50|0|0|0|0|0|0|0",
    )
    val cfgOut = roundTrip(SetConfigPacket.STREAM_CODEC, cfg)
    check(cfgOut.entityId == 23 && cfgOut.scale.isNaN() && cfgOut.name == "千早爱音" && cfgOut.tint == cfg.tint)

    // 3. SetStatsPacket
    val stats = SetStatsPacket(31, GlbNpcStats().apply { healthRegen = 9; aggroRange = 24 })
    val statsOut = roundTrip(SetStatsPacket.STREAM_CODEC, stats)
    check(statsOut.entityId == 31 && statsOut.stats.healthRegen == 9 && statsOut.stats.aggroRange == 24)

    // 4. SetAiPacket
    val ai = SetAiPacket(32, GlbNpcAi().apply { walkingRange = 18; moveSpeed = 7 })
    val aiOut = roundTrip(SetAiPacket.STREAM_CODEC, ai)
    check(aiOut.entityId == 32 && aiOut.ai.walkingRange == 18 && aiOut.ai.moveSpeed == 7)

    // 5. SetAdvancedPacket
    val adv = SetAdvancedPacket(33, GlbNpcAdvanced().apply { faction = 4 })
    val advOut = roundTrip(SetAdvancedPacket.STREAM_CODEC, adv)
    check(advOut.entityId == 33 && advOut.advanced.faction == 4)

    // 6. SetScriptPacket
    val script = SetScriptPacket(34, NpcScriptData(
        "function interact(e){ e.npc.say('hi'); }", true, "market_01", "shop.js", "seller",
    ))
    check(roundTrip(SetScriptPacket.STREAM_CODEC, script) == script)
    val full = SetScriptPacket(35, NpcScriptData("界".repeat(8000), false, "猫".repeat(64), "案内.js", "guide"))
    check(roundTrip(SetScriptPacket.STREAM_CODEC, full) == full)

    // 7. RequestScriptConsolePacket
    val req = RequestScriptConsolePacket(35)
    check(roundTrip(RequestScriptConsolePacket.STREAM_CODEC, req) == req)

    // 8. SyncScriptConsolePacket
    val snap = GlbScriptConsoleSnapshot(
        enabled = true,
        errored = false,
        ownName = "demo.js",
        ownLines = listOf("line1", "line2"),
        world = listOf(GlbScriptConsoleSection("stage_demo.js", false, listOf("world1"))),
    )
    val syncConsole = SyncScriptConsolePacket(35, snap)
    check(roundTrip(SyncScriptConsolePacket.STREAM_CODEC, syncConsole) == syncConsole)

    // 9. SyncWorldDataPacket
    val worldTag = CompoundTag().apply { putInt("Rev", 7) }
    val syncWorld = SyncWorldDataPacket(worldTag)
    check(roundTrip(SyncWorldDataPacket.STREAM_CODEC, syncWorld).tag.getInt("Rev") == 7)

    // 10. SetWorldSectionPacket
    val setSec = SetWorldSectionPacket(GlbNpcWorldData.SECTION_DIALOGS, CompoundTag().apply { putString("Tag", "ok") })
    val setSecOut = roundTrip(SetWorldSectionPacket.STREAM_CODEC, setSec)
    check(setSecOut.section == GlbNpcWorldData.SECTION_DIALOGS && setSecOut.tag.getString("Tag") == "ok")

    // 11. ScriptCameraPacket (including focus list cap & tick cap)
    val cam = ScriptCameraPacket(
        mode = ScriptCameraPacket.MODE_FRAME,
        x = 1.5, y = 65.0, z = -3.25,
        lookX = 0.0, lookY = 0.0, lookZ = 0.0,
        entityId = ScriptCameraPacket.NO_ENTITY,
        ticks = 999,
        focusIds = (1..25).toList(),
    )
    val camOut = roundTrip(ScriptCameraPacket.STREAM_CODEC, cam)
    check(camOut.ticks == ScriptCameraPacket.MAX_TICKS)
    check(camOut.focusIds == (1..ScriptCameraPacket.MAX_FOCUS).toList())

    // 12. ScriptCameraLensPacket (NaN preservation + clamping)
    val lens = ScriptCameraLensPacket(fov = 250f, roll = Float.NaN, obstacle = ScriptCameraLensPacket.OBSTACLE_ON, ticks = 40)
    val lensOut = roundTrip(ScriptCameraLensPacket.STREAM_CODEC, lens)
    check(lensOut.fov == ScriptCameraLensPacket.MAX_FOV && lensOut.roll.isNaN() && lensOut.obstacle == 1 && lensOut.ticks == 40)

    // 13. ScriptEffectPacket (RGB masking & tick cap)
    val fx = ScriptEffectPacket(88, ScriptEffectPacket.KIND_BUBBLE, 0xFF123456.toInt(), "Hello!", 500)
    val fxOut = roundTrip(ScriptEffectPacket.STREAM_CODEC, fx)
    check(fxOut.entityId == 88 && fxOut.color == 0x123456 && fxOut.text == "Hello!" && fxOut.ticks == ScriptEffectPacket.MAX_TICKS)

    // S2C malformed packet pre-dispatch guards
    ClientEventDispatcher.clear()
    try {
        val ctx = immediatePayloadContext()
        val received = ArrayList<ClientBridgeEvent>()
        val sub = ClientEventDispatcher.subscribeAll { received += it }

        // Malformed packets must be dropped before touching the dispatcher
        ScriptCameraPacket.handleClient(ScriptCameraPacket(99, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, -1, 10), ctx)
        ScriptCameraPacket.handleClient(ScriptCameraPacket(ScriptCameraPacket.MODE_ATTACH, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, -1, 10), ctx)
        ScriptCameraPacket.handleClient(ScriptCameraPacket(ScriptCameraPacket.MODE_FRAME, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, -1, 10, emptyList()), ctx)
        ScriptCameraPacket.handleClient(ScriptCameraPacket(ScriptCameraPacket.MODE_SET, Double.NaN, 0.0, 0.0, 0.0, 0.0, 0.0, -1, 10), ctx)
        ScriptCameraLensPacket.handleClient(ScriptCameraLensPacket(Float.POSITIVE_INFINITY, 0f, -1, 10), ctx)
        ScriptEffectPacket.handleClient(ScriptEffectPacket(1, ScriptEffectPacket.KIND_BUBBLE, 0, "   ", 10), ctx)
        ScriptEffectPacket.handleClient(ScriptEffectPacket(1, 9, 0, "x", 10), ctx)
        check(received.isEmpty()) { "malformed S2C packets leaked to dispatcher: $received" }

        // Valid S2C packets dispatch cleanly
        ScriptCameraPacket.handleClient(ScriptCameraPacket(ScriptCameraPacket.MODE_RESET, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, -1, 10), ctx)
        ScriptCameraLensPacket.handleClient(ScriptCameraLensPacket(60f, 5f, 1, 10), ctx)
        ScriptEffectPacket.handleClient(ScriptEffectPacket(2, ScriptEffectPacket.KIND_FLASH, 0xABCDEF, "", 15), ctx)
        SyncWorldDataPacket.handleClient(syncWorld, ctx)
        SyncScriptConsolePacket.handleClient(syncConsole, ctx)
        check(received.size == 5) { "expected 5 valid S2C events dispatched, got ${received.size}" }
        sub.unsubscribe()
    } finally {
        ClientEventDispatcher.clear()
    }
}

// ---- Suite 7: Static architecture boundary enforcement ----

private fun testStaticArchitectureBoundaries(projectDir: Path) {
    val root = projectDir.resolve("src/main/kotlin/com/huashanlunjian/glbrender")
    check(Files.isDirectory(root)) { "source root not found: $root" }

    fun ktFilesUnder(subpath: String): List<Path> {
        val dir = if (subpath.isEmpty()) root else root.resolve(subpath)
        check(Files.isDirectory(dir)) { "expected package directory missing: $dir" }
        return Files.walk(dir).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.toString().endsWith(".kt") }.toList()
        }
    }

    fun importsOf(file: Path): List<String> = Files.readAllLines(file)
        .map { it.trim() }
        .filter { it.startsWith("import ") }
        .map { it.removePrefix("import ").trim() }

    // 1. P0 net/core must be pure JVM (zero MC / NeoForge / npc / stage / client)
    val pureForbidden = listOf(
        "net.minecraft.",
        "net.neoforged.",
        "com.huashanlunjian.glbrender.npc.",
        "com.huashanlunjian.glbrender.stage.",
        "com.huashanlunjian.glbrender.client.",
    )
    for (file in ktFilesUnder("net/core")) {
        for (imp in importsOf(file)) {
            check(pureForbidden.none { imp.startsWith(it) }) {
                "P0 boundary violation in ${root.relativize(file)}: forbidden import $imp"
            }
        }
    }

    // 2. P1 net/bridge & P2 net/transport must be dedicated-server safe (zero client imports)
    val clientForbidden = listOf(
        "net.minecraft.client.",
        "com.huashanlunjian.glbrender.client.",
    )
    for (sub in listOf("net/bridge", "net/transport")) {
        for (file in ktFilesUnder(sub)) {
            for (imp in importsOf(file)) {
                check(clientForbidden.none { imp.startsWith(it) }) {
                    "server-safety violation in ${root.relativize(file)}: forbidden client import $imp"
                }
            }
        }
    }

    // 3. Single PacketDistributor call site + zero legacy GlbNpcClientHooks / GlbNpcEditing imports outside compat shims
    for (file in ktFilesUnder("")) {
        val rel = root.relativize(file).toString().replace('\\', '/')
        if (rel.startsWith("tools/")) continue
        for (imp in importsOf(file)) {
            if (imp == "net.neoforged.neoforge.network.PacketDistributor") {
                check(rel == "net/transport/NetworkGateway.kt") {
                    "PacketDistributor must only be imported in net/transport/NetworkGateway.kt, found in $rel"
                }
            }
            if (imp == "com.huashanlunjian.glbrender.npc.GlbNpcClientHooks") {
                check(rel == "npc/GlbNpcClientHooks.kt") {
                    "legacy GlbNpcClientHooks must not be imported in production code, found in $rel"
                }
            }
            if (imp == "com.huashanlunjian.glbrender.npc.net.GlbNpcEditing") {
                check(rel == "npc/net/GlbNpcEditing.kt") {
                    "legacy GlbNpcEditing must not be imported in production code, found in $rel"
                }
            }
        }
    }
}
