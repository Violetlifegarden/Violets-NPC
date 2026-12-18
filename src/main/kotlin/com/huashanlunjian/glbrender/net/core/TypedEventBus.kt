package com.huashanlunjian.glbrender.net.core

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Cancellable handle returned when subscribing to a bus or change notifier.
 *
 * Idempotent: calling [unsubscribe] or [close] more than once is a safe no-op.
 */
fun interface Subscription : AutoCloseable {
    fun unsubscribe()

    override fun close() = unsubscribe()

    companion object {
        val NOOP: Subscription = Subscription {}
    }
}

/**
 * Pure-JVM, thread-safe, strongly-typed event bus with deterministic priority ordering and subscriber fault isolation.
 *
 * Lower [priority] values execute first; listeners with equal priority run in registration order. Read/dispatch paths
 * iterate over immutable snapshots without locking so listeners may safely subscribe or unsubscribe during dispatch.
 */
class TypedEventBus<E : Any>(
    private val errorHandler: (event: E, error: Throwable) -> Unit = { _, error -> throw error },
) {
    private data class Entry<E : Any>(
        val priority: Int,
        val sequence: Long,
        val handler: (E) -> Unit,
    ) : Comparable<Entry<E>> {
        override fun compareTo(other: Entry<E>): Int {
            val byPriority = priority.compareTo(other.priority)
            return if (byPriority != 0) byPriority else sequence.compareTo(other.sequence)
        }
    }

    private val lock = Any()
    private val sequence = AtomicLong(0L)
    private val buckets = ConcurrentHashMap<Class<*>, List<Entry<E>>>()

    @Volatile
    private var globalListeners: List<Entry<E>> = emptyList()

    /**
     * Subscribes [handler] to events of exact runtime class [eventType].
     * Lower [priority] runs earlier; equal priorities preserve registration order.
     */
    @Suppress("UNCHECKED_CAST")
    fun <T : E> subscribe(
        eventType: Class<T>,
        priority: Int = 0,
        handler: (T) -> Unit,
    ): Subscription {
        val entry = Entry<E>(
            priority = priority,
            sequence = sequence.incrementAndGet(),
            handler = { event -> handler(event as T) },
        )
        synchronized(lock) {
            val current = buckets[eventType].orEmpty()
            buckets[eventType] = (current + entry).sorted()
        }
        val active = AtomicBoolean(true)
        return Subscription {
            if (!active.compareAndSet(true, false)) return@Subscription
            synchronized(lock) {
                val current = buckets[eventType] ?: return@synchronized
                val updated = current.filterNot { it === entry }
                if (updated.isEmpty()) {
                    buckets.remove(eventType)
                } else {
                    buckets[eventType] = updated
                }
            }
        }
    }

    /**
     * Subscribes [handler] as a global observer receiving every event published to this bus.
     */
    fun subscribeAll(priority: Int = 0, handler: (E) -> Unit): Subscription {
        val entry = Entry(
            priority = priority,
            sequence = sequence.incrementAndGet(),
            handler = handler,
        )
        synchronized(lock) {
            globalListeners = (globalListeners + entry).sorted()
        }
        val active = AtomicBoolean(true)
        return Subscription {
            if (!active.compareAndSet(true, false)) return@Subscription
            synchronized(lock) {
                globalListeners = globalListeners.filterNot { it === entry }
            }
        }
    }

    /**
     * Dispatches [event] to all matching subscribers in priority/registration order.
     *
     * Returns the number of subscribers invoked (including any whose exception was delegated to [errorHandler]).
     */
    fun publish(event: E): Int {
        val typed = buckets[event::class.java].orEmpty()
        val globals = globalListeners
        if (typed.isEmpty() && globals.isEmpty()) return 0

        val targets: List<Entry<E>> = when {
            globals.isEmpty() -> typed
            typed.isEmpty() -> globals
            else -> mergeSorted(typed, globals)
        }
        for (entry in targets) {
            try {
                entry.handler(event)
            } catch (t: Throwable) {
                errorHandler(event, t)
            }
        }
        return targets.size
    }

    fun hasSubscribers(eventType: Class<out E>): Boolean =
        buckets[eventType]?.isNotEmpty() == true || globalListeners.isNotEmpty()

    inline fun <reified T : E> subscribe(
        priority: Int = 0,
        noinline handler: (T) -> Unit,
    ): Subscription = subscribe(T::class.java, priority, handler)

    inline fun <reified T : E> hasSubscribers(): Boolean = hasSubscribers(T::class.java)

    fun subscriberCount(eventType: Class<out E>): Int =
        buckets[eventType]?.size ?: 0

    fun globalSubscriberCount(): Int = globalListeners.size

    fun clear(eventType: Class<out E>) {
        synchronized(lock) {
            buckets.remove(eventType)
        }
    }

    fun clear() {
        synchronized(lock) {
            buckets.clear()
            globalListeners = emptyList()
        }
    }

    private fun mergeSorted(a: List<Entry<E>>, b: List<Entry<E>>): List<Entry<E>> {
        val merged = ArrayList<Entry<E>>(a.size + b.size)
        var i = 0
        var j = 0
        while (i < a.size && j < b.size) {
            if (a[i] <= b[j]) {
                merged.add(a[i++])
            } else {
                merged.add(b[j++])
            }
        }
        while (i < a.size) merged.add(a[i++])
        while (j < b.size) merged.add(b[j++])
        return merged
    }
}
