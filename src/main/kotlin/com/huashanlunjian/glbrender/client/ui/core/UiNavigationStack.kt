package com.huashanlunjian.glbrender.client.ui.core

/**
 * Pure-JVM navigation stack with remembered root tab selection.
 *
 * The stack always sits atop an immutable [root] destination; pushing sub-routes opens nested views while preserving
 * [activeTabId] so returning to the root editor seamlessly restores the tab the user was working in.
 */
class UiNavigationStack<R : Any>(
    val root: R,
    initialTabId: String,
) {
    private val subStack = ArrayList<R>()
    private val listeners = ArrayList<(from: R, to: R) -> Unit>()

    var activeTabId: String = initialTabId
        private set

    val current: R
        get() = subStack.lastOrNull() ?: root

    /** Number of sub-routes stacked above [root] (0 when at root). */
    val depth: Int
        get() = subStack.size

    val isAtRoot: Boolean
        get() = subStack.isEmpty()

    /** Full breadcrumb path from [root] through the active top route. */
    fun entries(): List<R> = buildList(subStack.size + 1) {
        add(root)
        addAll(subStack)
    }

    fun selectTab(tabId: String) {
        require(tabId.isNotBlank()) { "tabId must not be blank" }
        activeTabId = tabId
    }

    /**
     * Pushes [route] onto the stack.
     *
     * Pushing [root] clears any nested routes and returns to root. When [allowDuplicateTop] is false (the default),
     * pushing a route equal to [current] is treated as a no-op and returns false.
     */
    fun push(route: R, allowDuplicateTop: Boolean = false): Boolean {
        val previous = current
        if (route == root) {
            if (subStack.isEmpty()) return false
            subStack.clear()
            notifyChange(previous, root)
            return true
        }
        if (!allowDuplicateTop && previous == route) return false
        subStack.add(route)
        notifyChange(previous, route)
        return true
    }

    /** Replaces the top sub-route with [route], or pushes it if currently at [root]. */
    fun replaceTop(route: R): Boolean {
        val previous = current
        if (route == root) {
            return push(root)
        }
        if (subStack.isEmpty()) {
            subStack.add(route)
        } else {
            if (previous == route) return false
            subStack[subStack.lastIndex] = route
        }
        notifyChange(previous, route)
        return true
    }

    /**
     * Pops the top sub-route and returns the new [current] destination, or null if already at [root].
     */
    fun pop(): R? {
        if (subStack.isEmpty()) return null
        val previous = subStack.removeAt(subStack.lastIndex)
        val next = current
        notifyChange(previous, next)
        return next
    }

    /** Clears all nested sub-routes and returns [root]. */
    fun popToRoot(): R {
        if (subStack.isEmpty()) return root
        val previous = current
        subStack.clear()
        notifyChange(previous, root)
        return root
    }

    /** Resets stack state and optionally updates [activeTabId]. */
    fun reset(tabId: String = activeTabId) {
        require(tabId.isNotBlank()) { "tabId must not be blank" }
        activeTabId = tabId
        subStack.clear()
    }

    /** Registers a transition listener and returns an idempotent unsubscribe closure. */
    fun addListener(listener: (from: R, to: R) -> Unit): () -> Unit {
        listeners.add(listener)
        var active = true
        return {
            if (active) {
                active = false
                listeners.remove(listener)
            }
        }
    }

    private fun notifyChange(from: R, to: R) {
        if (listeners.isEmpty()) return
        val snapshot = listeners.toList()
        for (listener in snapshot) {
            listener(from, to)
        }
    }
}
