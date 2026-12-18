package com.huashanlunjian.glbrender.client.ui.core

/**
 * Pure-JVM paging controller for one-entry-per-page list editors (such as world data managers).
 *
 * Encapsulates index clamping, wrap-around stepping, add/remove selection updates, and empty-list presentation.
 */
class PagedListState(initialCount: Int = 0) {
    var itemCount: Int = initialCount.coerceAtLeast(0)
        private set

    var currentIndex: Int = 0
        private set

    val isEmpty: Boolean
        get() = itemCount == 0

    val canPage: Boolean
        get() = itemCount > 1

    val canRemove: Boolean
        get() = itemCount > 0

    /** Updates [itemCount] and clamps [currentIndex] into valid bounds. */
    fun syncCount(newCount: Int): Int {
        itemCount = newCount.coerceAtLeast(0)
        currentIndex = if (itemCount == 0) 0 else currentIndex.coerceIn(0, itemCount - 1)
        return currentIndex
    }

    /** Moves [currentIndex] by [delta] with wrap-around; returns true if the page changed. */
    fun step(delta: Int): Boolean {
        if (itemCount <= 1 || delta == 0) return false
        val next = Math.floorMod(currentIndex + delta, itemCount)
        if (next == currentIndex) return false
        currentIndex = next
        return true
    }

    /** Selects [index] clamped to valid bounds; returns true if the selected index changed. */
    fun select(index: Int): Boolean {
        if (itemCount == 0) {
            currentIndex = 0
            return false
        }
        val clamped = index.coerceIn(0, itemCount - 1)
        if (clamped == currentIndex) return false
        currentIndex = clamped
        return true
    }

    /** Updates count after adding an item and focuses the newly added tail element. */
    fun onItemAdded(newCount: Int): Int {
        itemCount = newCount.coerceAtLeast(0)
        currentIndex = (itemCount - 1).coerceAtLeast(0)
        return currentIndex
    }

    /** Updates count after removing an item and keeps the selection within valid bounds. */
    fun onItemRemoved(newCount: Int): Int = syncCount(newCount)

    /** Formatted page counter matching the existing `1 / N` header convention (displays `1 / 1` when empty). */
    fun indicatorText(): String = "${currentIndex + 1} / ${maxOf(itemCount, 1)}"
}
