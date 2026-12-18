package com.huashanlunjian.glbrender.net.bridge

import com.huashanlunjian.glbrender.net.core.Subscription
import com.huashanlunjian.glbrender.net.core.TypedEventBus
import com.mojang.logging.LogUtils

/**
 * Global strongly-typed client bridge event dispatcher replacing the unicast callback bag [com.huashanlunjian.glbrender.npc.GlbNpcClientHooks].
 *
 * On a dedicated server, no client subscribers register and [publish] is a safe zero-side-effect no-op.
 * On the client, multiple subsystems may subscribe independently with deterministic priority ordering,
 * isolated exception handling, and cancellable [Subscription] handles.
 */
object ClientEventDispatcher {
    private val LOGGER = LogUtils.getLogger()

    private val bus = TypedEventBus<ClientBridgeEvent> { event, error ->
        LOGGER.error("glbrender: client bridge subscriber failed handling {}", event::class.java.simpleName, error)
    }

    fun <T : ClientBridgeEvent> subscribe(
        eventType: Class<T>,
        priority: Int = 0,
        handler: (T) -> Unit,
    ): Subscription = bus.subscribe(eventType, priority, handler)

    inline fun <reified T : ClientBridgeEvent> subscribe(
        priority: Int = 0,
        noinline handler: (T) -> Unit,
    ): Subscription = subscribe(T::class.java, priority, handler)

    fun subscribeAll(priority: Int = 0, handler: (ClientBridgeEvent) -> Unit): Subscription =
        bus.subscribeAll(priority, handler)

    fun publish(event: ClientBridgeEvent): Int = bus.publish(event)

    fun hasSubscribers(eventType: Class<out ClientBridgeEvent>): Boolean = bus.hasSubscribers(eventType)

    inline fun <reified T : ClientBridgeEvent> hasSubscribers(): Boolean = hasSubscribers(T::class.java)

    fun subscriberCount(eventType: Class<out ClientBridgeEvent>): Int = bus.subscriberCount(eventType)

    fun clear() {
        bus.clear()
    }
}
