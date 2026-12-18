package com.huashanlunjian.glbrender.client.npc.editor

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.components.EditBox
import net.minecraft.network.chat.Component

/**
 * A CustomNPC-style editable text field (`GuiTextFieldNop`) that commits on Enter and (optionally) on blur/flush,
 * with dirty-value deduplication so focusing and leaving a field without changing text never sends redundant packets.
 */
class GlbCommitField(
    font: Font,
    x: Int,
    y: Int,
    width: Int,
    initial: String,
    private val maxLength: Int = MAX_LENGTH,
    private val commitOnBlur: Boolean = true,
    private val onCommit: (String) -> Unit,
) : EditBox(font, x, y, width, HEIGHT, Component.empty()) {

    private var lastCommitted: String = initial

    init {
        setMaxLength(maxLength)
        value = initial
        // EditBox.setValue may truncate to maxLength; keep lastCommitted aligned with the actual box text.
        lastCommitted = value
    }

    /** Commits the current text only if it differs from the last committed value. */
    fun commitIfDirty(): Boolean {
        val current = value
        if (current == lastCommitted) return false
        lastCommitted = current
        onCommit(current)
        return true
    }

    /** Updates the displayed value and marks it clean so programmatic refreshes do not trigger a commit. */
    fun syncValue(newValue: String) {
        value = newValue
        lastCommitted = value
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (isEnter(keyCode)) {
            commitIfDirty()
            setFocused(false)
            return true
        }
        return super.keyPressed(keyCode, scanCode, modifiers)
    }

    override fun setFocused(focused: Boolean) {
        val wasFocused = isFocused
        super.setFocused(focused)
        if (commitOnBlur && wasFocused && !focused) {
            commitIfDirty()
        }
    }

    private fun isEnter(keyCode: Int): Boolean =
        keyCode == InputConstants.KEY_RETURN || keyCode == InputConstants.KEY_NUMPADENTER

    companion object {
        const val HEIGHT = 18
        const val MAX_LENGTH = 64
    }
}
