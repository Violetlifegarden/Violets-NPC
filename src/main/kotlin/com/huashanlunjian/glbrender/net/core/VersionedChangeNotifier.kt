package com.huashanlunjian.glbrender.net.core

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure-JVM monotonic versioned change notifier for client-side mirrored caches (such as world tables).
 *
 * Subscribers receive the new snapshot and monotonically increasing revision number; an exception in one listener
 * is forwarded to [errorHandler] without preventing subsequent subscribers from updating.
 */
class VersionedChangeNotifier<T>(
    private val errorHandler: (Throwable) -> Unit = { throw it },
) {
    private val versionCounter = AtomicLong(0L)
    private val listeners = CopyOnWriteArrayList<(T, Long) -> Unit>()

    /** Current monotonic revision; starts at 0 before the first update. */
    val version: Long
        get() = versionCounter.get()

    /** Registers [listener] to be notified on future changes; returns an idempotent [Subscription]. */
    fun subscribe(listener: (value: T, version: Long) -> Unit): Subscription {
        listeners.add(listener)
        val active = AtomicBoolean(true)
        return Subscription {
            if (active.compareAndSet(true, false)) {
                listeners.remove(listener)
            }
        }
    }

    /** Bumps [version] and notifies every current subscriber with ([value], newVersion). */
    fun notifyChanged(value: T): Long {
        val next = versionCounter.incrementAndGet()
        for (listener in listeners) {
            try {
                listener(value, next)
            } catch (t: Throwable) {
                errorHandler(t)
            }
        }
        return next
    }

    fun subscriberCount(): Int = listeners.size

    fun clearSubscribers() {
        listeners.clear()
    }
}
