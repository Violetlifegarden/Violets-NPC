package com.huashanlunjian.glbrender.client.npc.editor

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.narration.NarrationElementOutput
import net.minecraft.network.chat.Component
import net.minecraft.Util
import org.lwjgl.glfw.GLFW

/**
 * A minimal multi-line code editor: line-based text, a single caret (no selection), vertical scrolling for the line
 * count and horizontal scrolling for overlong lines. 1.21.1 has no multi-line text widget (`MultiLineEditBox` arrived
 * later), and the script page needs somewhere to type before any of the richer editing affordances exist.
 *
 * Keys: Enter splits, Backspace/Delete join, arrows/Home/End move, Ctrl+V pastes (newlines allowed), mouse click
 * positions the caret, wheel scrolls. Every edit is local; the owning screen commits the [value] when it closes.
 */
class GlbScriptField(
    private val font: Font,
    x: Int,
    y: Int,
    width: Int,
    height: Int,
    initial: String,
    private val maxLength: Int = MAX_LENGTH,
) : AbstractWidget(x, y, width, height, Component.empty()) {

    private val lines = ArrayList<String>()
    private var caretLine = 0
    private var caretCol = 0

    /** First visible line and the pixel offset into it, so the caret stays inside the box. */
    private var firstLine = 0
    private var scrollPx = 0

    val value: String
        get() = lines.joinToString("\n")

    init {
        setValue(initial)
    }

    fun setValue(text: String) {
        lines.clear()
        lines.addAll(splitLines(text))
        caretLine = lines.lastIndex
        caretCol = lines[caretLine].length
        firstLine = 0
        scrollPx = 0
    }

    override fun renderWidget(g: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        g.fill(x, y, x + width, y + height, if (isFocused) BG_FOCUSED else BG)
        g.fill(x, y, x + width, y + 1, BORDER)
        g.fill(x, y + height - 1, x + width, y + height, BORDER)
        g.fill(x, y, x + 1, y + height, BORDER)
        g.fill(x + width - 1, y, x + width, y + height, BORDER)
        keepCaretVisible()
        g.enableScissor(x + 1, y + 1, x + width - 1, y + height - 1)
        val visible = visibleLines()
        for (row in 0 until visible) {
            val index = firstLine + row
            if (index > lines.lastIndex) break
            g.drawString(font, lines[index], x + PAD - scrollPx, y + PAD + row * LINE, TEXT, false)
        }
        if (isFocused && (Util.getMillis() / 500L) % 2L == 0L) {
            val row = caretLine - firstLine
            if (row in 0 until visible) {
                val caretX = x + PAD - scrollPx + font.width(lines[caretLine].substring(0, caretCol))
                val caretY = y + PAD + row * LINE
                g.fill(caretX, caretY, caretX + 1, caretY + font.lineHeight, CARET)
            }
        }
        g.disableScissor()
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        val control = (modifiers and GLFW.GLFW_MOD_CONTROL) != 0
        when (keyCode) {
            GLFW.GLFW_KEY_BACKSPACE -> backspace()
            GLFW.GLFW_KEY_DELETE -> deleteForward()
            GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> insert("\n")
            GLFW.GLFW_KEY_LEFT -> if (control) caretToLineStart() else moveLeft()
            GLFW.GLFW_KEY_RIGHT -> if (control) caretToLineEnd() else moveRight()
            GLFW.GLFW_KEY_UP -> moveUp()
            GLFW.GLFW_KEY_DOWN -> moveDown()
            GLFW.GLFW_KEY_HOME -> caretToLineStart()
            GLFW.GLFW_KEY_END -> caretToLineEnd()
            GLFW.GLFW_KEY_V -> if (control) insert(Minecraft.getInstance().keyboardHandler.clipboard) else return false
            else -> return false
        }
        return true
    }

    override fun charTyped(codePoint: Char, modifiers: Int): Boolean {
        if (codePoint < ' ' || codePoint == '\t' || codePoint == '\u007F') return false
        insert(codePoint.toString())
        return true
    }

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (button != 0 || !isMouseOver(mouseX, mouseY)) return false
        setFocused(true)
        val row = ((mouseY - y - PAD) / LINE).toInt().coerceAtLeast(0)
        caretLine = (firstLine + row).coerceIn(0, lines.lastIndex)
        caretCol = columnAt(mouseX.toInt() - x - PAD + scrollPx)
        return true
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        if (!isMouseOver(mouseX, mouseY)) return false
        firstLine = (firstLine - scrollY.toInt()).coerceIn(0, maxFirstLine())
        return true
    }

    override fun updateWidgetNarration(output: NarrationElementOutput) {
        defaultButtonNarrationText(output)
    }

    // ---- editing ----

    /** Inserts [text] at the caret; embedded newlines split the current line (the Ctrl+V paste path). */
    private fun insert(text: String) {
        if (text.isEmpty()) return
        if (value.length + text.length > maxLength) return
        val parts = splitLines(text)
        val line = lines[caretLine]
        val head = line.substring(0, caretCol)
        val tail = line.substring(caretCol)
        if (parts.size == 1) {
            lines[caretLine] = head + parts[0] + tail
            caretCol += parts[0].length
            return
        }
        lines[caretLine] = head + parts[0]
        for (index in 1 until parts.lastIndex) lines.add(caretLine + index, parts[index])
        val last = parts.lastIndex
        lines.add(caretLine + last, parts[last] + tail)
        caretLine += last
        caretCol = parts[last].length
    }

    private fun backspace() {
        val line = lines[caretLine]
        if (caretCol > 0) {
            lines[caretLine] = line.removeRange(caretCol - 1, caretCol)
            caretCol--
        } else if (caretLine > 0) {
            val previous = lines[caretLine - 1]
            lines[caretLine - 1] = previous + line
            lines.removeAt(caretLine)
            caretLine--
            caretCol = previous.length
        }
        clampScroll()
    }

    private fun deleteForward() {
        val line = lines[caretLine]
        if (caretCol < line.length) {
            lines[caretLine] = line.removeRange(caretCol, caretCol + 1)
        } else if (caretLine < lines.lastIndex) {
            lines[caretLine] = line + lines[caretLine + 1]
            lines.removeAt(caretLine + 1)
        }
        clampScroll()
    }

    private fun moveLeft() {
        when {
            caretCol > 0 -> caretCol--
            caretLine > 0 -> {
                caretLine--
                caretCol = lines[caretLine].length
            }
        }
    }

    private fun moveRight() {
        when {
            caretCol < lines[caretLine].length -> caretCol++
            caretLine < lines.lastIndex -> {
                caretLine++
                caretCol = 0
            }
        }
    }

    private fun moveUp() {
        if (caretLine == 0) return
        caretCol = caretCol.coerceAtMost(lines[--caretLine].length)
    }

    private fun moveDown() {
        if (caretLine == lines.lastIndex) return
        caretCol = caretCol.coerceAtMost(lines[++caretLine].length)
    }

    private fun caretToLineStart() {
        caretCol = 0
    }

    private fun caretToLineEnd() {
        caretCol = lines[caretLine].length
    }

    // ---- layout helpers ----

    private fun visibleLines(): Int = ((height - PAD * 2) / LINE).coerceAtLeast(1)

    private fun maxFirstLine(): Int = (lines.size - visibleLines()).coerceAtLeast(0)

    private fun clampScroll() {
        firstLine = firstLine.coerceIn(0, maxFirstLine())
        if (caretLine < firstLine) firstLine = caretLine
        val lastVisible = firstLine + visibleLines() - 1
        if (caretLine > lastVisible) firstLine = (caretLine - visibleLines() + 1).coerceAtMost(maxFirstLine())
    }

    private fun keepCaretVisible() {
        clampScroll()
        val visible = visibleLines()
        val row = caretLine - firstLine
        if (row !in 0 until visible) return
        val caretX = font.width(lines[caretLine].substring(0, caretCol))
        val inner = width - PAD * 2
        if (caretX - scrollPx > inner) scrollPx = caretX - inner
        if (caretX - scrollPx < 0) scrollPx = caretX
    }

    /** Nearest character boundary to a horizontal pixel offset within the caret line. */
    private fun columnAt(pixel: Int): Int {
        val line = lines[caretLine]
        var column = 0
        var widthSoFar = 0
        while (column < line.length) {
            val next = widthSoFar + font.width(line[column].toString())
            if (next > pixel) break
            widthSoFar = next
            column++
        }
        return column
    }

    private fun splitLines(text: String): List<String> {
        if (text.isEmpty()) return listOf("")
        return text.split('\n').map { it.replace("\r", "") }
    }

    private companion object {
        const val LINE = 10
        const val PAD = 3
        const val MAX_LENGTH = 8000
        const val TEXT = 0xFFE0E0E0.toInt()
        const val CARET = 0xFFFFFFFF.toInt()
        const val BG = 0xFF1A1A1A.toInt()
        const val BG_FOCUSED = 0xFF0F0F0F.toInt()
        const val BORDER = 0xFF5A5A5A.toInt()
    }
}
