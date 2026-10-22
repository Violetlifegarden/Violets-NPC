package com.huashanlunjian.glbrender.tools.editor

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.Graphics
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.image.BufferedImage
import java.util.Locale
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSlider
import javax.swing.JSpinner
import javax.swing.JTextField
import javax.swing.JTree
import javax.swing.SpinnerNumberModel
import javax.swing.SwingConstants
import javax.swing.Timer
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Everything the Swing side may read or write. The render loop runs on the GL thread and publishes a fresh
 * [image] every frame; the UI only ever writes plain floats/ints that the loop picks up next frame, and
 * structural changes (clip switches, keys) go through epochs so the GL thread performs them.
 */
class EditorUiState {
    @Volatile var image: BufferedImage? = null
    @Volatile var clipIndex: Int = -1
    @Volatile var clipEpoch: Int = 0
    @Volatile var playing: Boolean = true
    /** Written by the UI on a scrub; the GL thread consumes it and resets to -1. */
    @Volatile var seekSeconds: Float = -1f
    @Volatile var time: Float = 0f
    @Volatile var duration: Float = 2f
    @Volatile var yawDeg: Float = GlbEditorSession.DEFAULT_YAW
    @Volatile var pitchDeg: Float = GlbEditorSession.DEFAULT_PITCH
    @Volatile var distance: Float = 3f
    @Volatile var targetY: Float = 0.9f
    @Volatile var running: Boolean = true

    // Additive layer editing. The GL thread publishes the sampled track back into editX/Y/Z; the UI writes
    // them while the sliders are dragged and raises editDirty so that drag wins over the sample.
    @Volatile var selectedNode: Int = -1
    @Volatile var selectedBone: String = ""
    @Volatile var editX: Float = 0f
    @Volatile var editY: Float = 0f
    @Volatile var editZ: Float = 0f
    @Volatile var editDirty: Boolean = false
    @Volatile var draggingSliders: Boolean = false
    /** Bumped by the GL thread after it published new slider values. */
    @Volatile var liveEpoch: Int = 0
    @Volatile var keySnapshot: List<KeyView> = emptyList()
    @Volatile var keyEpoch: Int = 0
    @Volatile var addKeyEpoch: Int = 0
    @Volatile var removeKeyEpoch: Int = 0
    @Volatile var durationEpoch: Int = 0
    @Volatile var requestedDuration: Float = 2f
    @Volatile var saveEpoch: Int = 0
    @Volatile var savePath: String = ""
    @Volatile var status: String = " "

    /** A click on the viewport: pixel inside the render, in render pixels. Consumed like a seek. */
    @Volatile var pickX: Float = 0f
    @Volatile var pickY: Float = 0f
    @Volatile var pickEpoch: Int = 0
    /** Bumped by the GL thread after a viewport click picked a bone, so the tree can follow. */
    @Volatile var selectionEpoch: Int = 0
    @Volatile var boneRegions: Boolean = false
}

/** The editor's frame: viewport, clip picker, transport, hierarchy and the keyframe controls. Construct on the EDT. */
class EditorWindow(
    private val session: GlbEditorSession,
    private val state: EditorUiState,
) : JFrame("glTF 动画编辑器 — ${session.modelName}") {
    private var syncingSlider = false
    private var syncingSliders = false
    private var syncingDuration = false
    private var appliedLiveEpoch = -1
    private var appliedKeyEpoch = -1
    private var appliedSelectionEpoch = -1

    private val slider = JSlider(0, 1000, 0)
    private val timeLabel = JLabel("0.00 / 0.00 s")
    private val playButton = JButton("暂停")
    private val boneLabel = JLabel("未选择骨骼")
    private val boneSwatch = JPanel().apply {
        preferredSize = Dimension(12, 12)
        minimumSize = Dimension(12, 12)
        maximumSize = Dimension(12, 12)
        border = BorderFactory.createLineBorder(Color.DARK_GRAY)
        isVisible = false
    }
    private val boneModeButton = JButton()
    private var boneTree: JTree? = null
    private val treePaths = HashMap<Int, TreePath>()
    private val statusLabel = JLabel(" ")
    private val keyModel = DefaultListModel<String>()
    private val keyList = JList(keyModel)
    private val durationSpinner = JSpinner(SpinnerNumberModel(2.0, 0.1, 60.0, 0.1))
    private val pathField = JTextField(state.savePath)
    private var shownKeys: List<KeyView> = emptyList()

    private val controlX = RotationControl("X") { state.editX = it }
    private val controlY = RotationControl("Y") { state.editY = it }
    private val controlZ = RotationControl("Z") { state.editZ = it }

    private val uiTimer: Timer

    init {
        defaultCloseOperation = DO_NOTHING_ON_CLOSE
        addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent) {
                state.running = false
            }
        })

        contentPane.layout = BorderLayout()
        contentPane.add(ViewportPanel(state), BorderLayout.CENTER)
        val side = buildSidePanel()
        contentPane.add(
            JScrollPane(side).apply {
                border = null
                verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
                horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
                preferredSize = Dimension(PANEL_WIDTH + 20, 720)
            },
            BorderLayout.EAST,
        )
        contentPane.add(buildSaveBar(), BorderLayout.SOUTH)

        uiTimer = Timer(50) { syncUi() }.apply { start() }

        addWindowListener(object : WindowAdapter() {
            override fun windowClosed(e: WindowEvent) {
                uiTimer.stop()
            }
        })

        pack()
        setLocationRelativeTo(null)
        isVisible = true
    }

    private fun syncUi() {
        if (!slider.valueIsAdjusting && state.duration > 0f) {
            syncingSlider = true
            slider.value = ((state.time / state.duration) * 1000f).toInt().coerceIn(0, 1000)
            syncingSlider = false
        }
        timeLabel.text = format("%.2f / %.2f s", state.time, state.duration)
        if (state.playing != (playButton.text == "暂停")) playButton.text = if (state.playing) "暂停" else "播放"

        if (state.liveEpoch != appliedLiveEpoch) {
            appliedLiveEpoch = state.liveEpoch
            // Never fight the mouse: while a slider is held, the UI's value is the one being edited.
            if (!state.draggingSliders) {
                syncingSliders = true
                controlX.show(state.editX)
                controlY.show(state.editY)
                controlZ.show(state.editZ)
                syncingSliders = false
            }
        }

        if (state.keyEpoch != appliedKeyEpoch) {
            appliedKeyEpoch = state.keyEpoch
            shownKeys = state.keySnapshot
            keyModel.clear()
            shownKeys.forEach { key ->
                keyModel.addElement(
                    format("%.2fs    X %.0f°   Y %.0f°   Z %.0f°", key.time, key.x, key.y, key.z)
                )
            }
        }

        if (state.selectionEpoch != appliedSelectionEpoch) {
            appliedSelectionEpoch = state.selectionEpoch
            // A viewport click selected a bone on the GL thread; pull the tree and the sliders along.
            val tree = boneTree
            val path = treePaths[state.selectedNode]
            if (tree != null && path != null) {
                tree.selectionPath = path
                tree.scrollPathToVisible(path)
            } else {
                boneLabel.text = state.selectedBone.ifEmpty { "未选择骨骼" }
            }
        }

        val swatch = if (state.selectedNode >= 0) session.boneColor(state.selectedNode) else null
        boneSwatch.isVisible = swatch != null
        if (swatch != null) boneSwatch.background = swatch

        if (!syncingDuration) {
            val shown = (durationSpinner.value as Number).toFloat()
            if (abs(shown - state.duration) > 0.02f) {
                syncingDuration = true
                durationSpinner.value = state.duration.toDouble()
                syncingDuration = false
            }
        }

        statusLabel.text = state.status
    }

    private fun buildSidePanel(): JPanel {
        val panel = JPanel()
        panel.layout = BoxLayout(panel, BoxLayout.Y_AXIS)
        panel.border = BorderFactory.createEmptyBorder(10, 10, 10, 10)

        fun heading(text: String) = JLabel(text).apply {
            alignmentX = LEFT_ALIGNMENT
            font = font.deriveFont(font.size2D + 1f)
            border = BorderFactory.createEmptyBorder(10, 0, 4, 0)
        }

        fun hint(text: String) = JLabel(text).apply {
            alignmentX = LEFT_ALIGNMENT
            foreground = Color.GRAY
        }

        panel.add(JLabel(session.modelName).apply {
            alignmentX = LEFT_ALIGNMENT
            font = font.deriveFont(font.size2D + 3f)
        })
        panel.add(JLabel("${session.bones.size} 个节点 · ${session.animations.size} 段动画").apply {
            alignmentX = LEFT_ALIGNMENT
            foreground = Color.GRAY
        })

        panel.add(heading("动作"))
        val clipBox = JComboBox(arrayOf("绑定姿势") + session.clipNames)
        clipBox.selectedIndex = (state.clipIndex + 1).coerceIn(0, clipBox.itemCount - 1)
        clipBox.alignmentX = LEFT_ALIGNMENT
        clipBox.maximumSize = Dimension(Int.MAX_VALUE, 28)
        clipBox.addActionListener {
            state.clipIndex = clipBox.selectedIndex - 1
            state.clipEpoch++
        }
        panel.add(clipBox)

        panel.add(heading("播放"))
        val transport = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.X_AXIS)
            alignmentX = LEFT_ALIGNMENT
        }
        playButton.addActionListener {
            state.playing = !state.playing
            playButton.text = if (state.playing) "暂停" else "播放"
        }
        val restart = JButton("重播").apply {
            addActionListener {
                state.seekSeconds = 0f
                state.clipEpoch++ // a fresh clip state is the cheapest way to rewind
            }
        }
        transport.add(playButton)
        transport.add(Box.createHorizontalStrut(6))
        transport.add(restart)
        panel.add(transport)

        slider.alignmentX = LEFT_ALIGNMENT
        slider.maximumSize = Dimension(Int.MAX_VALUE, 24)
        slider.addChangeListener {
            if (syncingSlider) return@addChangeListener
            if (state.duration > 0f) {
                state.seekSeconds = slider.value / 1000f * state.duration
                state.playing = false
                playButton.text = "播放"
            }
        }
        panel.add(slider)
        timeLabel.alignmentX = LEFT_ALIGNMENT
        panel.add(timeLabel)

        panel.add(heading("视角"))
        panel.add(JButton("复位视角").apply {
            alignmentX = LEFT_ALIGNMENT
            addActionListener {
                state.yawDeg = GlbEditorSession.DEFAULT_YAW
                state.pitchDeg = GlbEditorSession.DEFAULT_PITCH
                state.distance = session.suggestedDistance()
                state.targetY = session.suggestedTargetY()
            }
        })
        panel.add(hint("左键拖动旋转 · 滚轮缩放 · 单击模型选中骨骼"))

        boneModeButton.text = boneModeText()
        boneModeButton.alignmentX = LEFT_ALIGNMENT
        boneModeButton.addActionListener {
            state.boneRegions = !state.boneRegions
            boneModeButton.text = boneModeText()
        }
        panel.add(boneModeButton)
        panel.add(hint("骨骼区域：每种颜色是一根骨骼的蒙皮范围"))

        panel.add(heading("骨骼"))
        val tree = buildBoneTree()
        panel.add(JScrollPane(tree).apply {
            alignmentX = LEFT_ALIGNMENT
            // Short enough that the rotation controls below stay on screen next to the tree they edit.
            preferredSize = Dimension(PANEL_WIDTH, 120)
            maximumSize = Dimension(Int.MAX_VALUE, 120)
        })
        panel.add(JPanel(BorderLayout(6, 0)).apply {
            alignmentX = LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 20)
            add(boneSwatch, BorderLayout.WEST)
            add(boneLabel, BorderLayout.CENTER)
        })

        panel.add(heading("叠加旋转（关键帧）"))
        panel.add(hint("拖滑条摆姿势，再点「添加关键帧」"))
        panel.add(controlX.row)
        panel.add(controlY.row)
        panel.add(controlZ.row)

        val keyButtons = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.X_AXIS)
            alignmentX = LEFT_ALIGNMENT
        }
        keyButtons.add(JButton("添加关键帧").apply {
            addActionListener {
                if (state.selectedNode < 0) state.status = "先在骨骼树里选一根骨骼" else state.addKeyEpoch++
            }
        })
        keyButtons.add(Box.createHorizontalStrut(6))
        keyButtons.add(JButton("删除最近帧").apply {
            addActionListener {
                if (state.selectedNode < 0) state.status = "先在骨骼树里选一根骨骼" else state.removeKeyEpoch++
            }
        })
        panel.add(keyButtons)

        keyList.alignmentX = LEFT_ALIGNMENT
        keyList.font = keyList.font.deriveFont(keyList.font.size2D - 1f)
        keyList.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount != 2) return
                val key = shownKeys.getOrNull(keyList.selectedIndex) ?: return
                state.seekSeconds = key.time
                state.playing = false
                playButton.text = "播放"
            }
        })
        panel.add(JScrollPane(keyList).apply {
            alignmentX = LEFT_ALIGNMENT
            preferredSize = Dimension(PANEL_WIDTH, 90)
            maximumSize = Dimension(Int.MAX_VALUE, 90)
        })
        panel.add(hint("双击关键帧跳到该时间"))

        // BoxLayout reports the summed preferred height; fixing only the width lets the scroll pane use it.
        val preferred = panel.preferredSize
        panel.preferredSize = Dimension(PANEL_WIDTH, preferred.height)
        return panel
    }

    /** Pinned under the viewport: the timeline length, the output file and the save trigger. */
    private fun buildSaveBar(): JPanel {
        val bar = JPanel(BorderLayout(12, 0)).apply {
            border = BorderFactory.createEmptyBorder(6, 10, 6, 10)
        }
        val left = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.X_AXIS)
            add(JLabel("时长(s) "))
            durationSpinner.preferredSize = Dimension(80, 26)
            durationSpinner.maximumSize = Dimension(80, 26)
            durationSpinner.addChangeListener {
                if (syncingDuration) return@addChangeListener
                state.requestedDuration = (durationSpinner.value as Number).toFloat()
                state.durationEpoch++
            }
            add(durationSpinner)
            add(Box.createHorizontalStrut(12))
            add(JLabel("输出 JSON "))
            pathField.preferredSize = Dimension(340, 26)
            add(pathField)
            add(Box.createHorizontalStrut(8))
            add(JButton("保存 JSON").apply {
                addActionListener {
                    state.savePath = pathField.text.trim()
                    state.saveEpoch++
                }
            })
        }
        bar.add(left, BorderLayout.WEST)
        statusLabel.foreground = Color(0x33, 0x66, 0x33)
        bar.add(statusLabel, BorderLayout.CENTER)
        return bar
    }

    private fun buildBoneTree(): JTree {
        val root = DefaultMutableTreeNode("scene")
        val parents = mutableListOf<Pair<Int, DefaultMutableTreeNode>>()
        for (row in session.bones) {
            while (parents.isNotEmpty() && parents.last().first >= row.depth) parents.removeAt(parents.lastIndex)
            val parent = parents.lastOrNull()?.second ?: root
            val node = DefaultMutableTreeNode(BoneNode(row))
            parent.add(node)
            parents.add(row.depth to node)
        }
        val tree = JTree(DefaultTreeModel(root)).apply {
            isRootVisible = false
            showsRootHandles = true
            // A rig is mostly hidden behind its first root otherwise; open the whole hierarchy once.
            var row = 0
            while (row < rowCount) {
                expandRow(row)
                row++
            }
            addTreeSelectionListener {
                val node = lastSelectedPathComponent as? DefaultMutableTreeNode
                val bone = (node?.userObject as? BoneNode)?.row
                val selectable = bone != null && bone.nodeIndex >= 0
                state.selectedNode = if (selectable) bone!!.nodeIndex else -1
                state.selectedBone = if (selectable) bone!!.label else ""
                boneLabel.text = if (selectable) "${bone!!.label}  #${bone.nodeIndex}" else "未选择骨骼"
            }
        }
        // Every row is expanded, so a row index equals the path a node index maps to; a viewport pick
        // uses this to select the matching row without walking the hierarchy again.
        treePaths.clear()
        for (row in 0 until tree.rowCount) {
            val path = tree.getPathForRow(row) ?: continue
            val bone = ((path.lastPathComponent as? DefaultMutableTreeNode)?.userObject as? BoneNode)?.row
                ?: continue
            if (bone.nodeIndex >= 0) treePaths.putIfAbsent(bone.nodeIndex, path)
        }
        boneTree = tree
        return tree
    }

    private fun boneModeText(): String = if (state.boneRegions) "骨骼区域：开" else "骨骼区域：关"

    private class BoneNode(val row: BoneRow) {
        override fun toString(): String =
            if (row.nodeIndex >= 0) "${row.label}  #${row.nodeIndex}" else row.label
    }

    /**
     * One axis of the additive rotation. The three sliders all write into [EditorUiState.editDirty], which
     * makes the GL thread hold this pose instead of re-sampling the track, until a key is added.
     */
    private inner class RotationControl(
        axis: String,
        private val write: (Float) -> Unit,
    ) {
        val slider = JSlider(-180, 180, 0)
        val valueLabel = JLabel("0°")
        val row: JPanel

        init {
            slider.maximumSize = Dimension(Int.MAX_VALUE, 24)
            slider.addChangeListener {
                if (syncingSliders) return@addChangeListener
                write(slider.value.toFloat())
                valueLabel.text = "${slider.value}°"
                state.editDirty = true
                state.draggingSliders = slider.valueIsAdjusting
            }
            valueLabel.horizontalAlignment = SwingConstants.RIGHT
            valueLabel.preferredSize = Dimension(52, 20)
            row = JPanel(BorderLayout(6, 0)).apply {
                alignmentX = LEFT_ALIGNMENT
                maximumSize = Dimension(Int.MAX_VALUE, 28)
                add(JLabel(axis).apply { preferredSize = Dimension(14, 20) }, BorderLayout.WEST)
                add(slider, BorderLayout.CENTER)
                add(valueLabel, BorderLayout.EAST)
            }
        }

        fun show(degrees: Float) {
            slider.value = degrees.roundToInt().coerceIn(-180, 180)
            valueLabel.text = "${slider.value}°"
        }
    }

    private fun format(pattern: String, vararg values: Any): String =
        String.format(Locale.ROOT, pattern, *values)

    private companion object {
        const val PANEL_WIDTH = 310
    }
}

/** Draws the latest frame and turns mouse gestures into orbit/zoom values in [state]. */
private class ViewportPanel(private val state: EditorUiState) : JPanel() {
    private var lastX = 0
    private var lastY = 0
    private var dragged = 0f

    init {
        background = Color(0x1A, 0x1A, 0x20)
        preferredSize = Dimension(620, 720)
        addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                lastX = e.x
                lastY = e.y
                dragged = 0f
            }

            override fun mouseReleased(e: MouseEvent) {
                // A press that barely moved is a click, not an orbit; picking on release keeps both
                // gestures on the same button.
                if (e.button == MouseEvent.BUTTON1 && dragged < CLICK_SLOP_PIXELS) pickAt(e.x, e.y)
            }
        })
        addMouseMotionListener(object : MouseAdapter() {
            override fun mouseDragged(e: MouseEvent) {
                val dx = e.x - lastX
                val dy = e.y - lastY
                lastX = e.x
                lastY = e.y
                dragged += abs(dx) + abs(dy)
                state.yawDeg -= dx * ORBIT_DEGREES_PER_PIXEL
                state.pitchDeg = (state.pitchDeg + dy * ORBIT_DEGREES_PER_PIXEL).coerceIn(-85f, 85f)
            }
        })
        addMouseWheelListener(object : MouseAdapter() {
            override fun mouseWheelMoved(e: MouseWheelEvent) {
                state.distance = (state.distance * exp(e.preciseWheelRotation.toFloat() * 0.12f))
                    .coerceIn(0.3f, 40f)
            }
        })
        Timer(16) { repaint() }.start()
    }

    /** Turns a viewport click into a pixel of the (letterboxed) render the GL thread picked. */
    private fun pickAt(x: Int, y: Int) {
        val image = state.image ?: return
        val scale = minOf(width.toFloat() / image.width, height.toFloat() / image.height)
        val left = (width - image.width * scale) / 2f
        val top = (height - image.height * scale) / 2f
        val imageX = (x - left) / scale
        val imageY = (y - top) / scale
        if (imageX < 0f || imageY < 0f || imageX >= image.width || imageY >= image.height) return
        state.pickX = imageX
        state.pickY = imageY
        state.pickEpoch++
    }

    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        val image = state.image ?: return
        val scale = minOf(width.toFloat() / image.width, height.toFloat() / image.height)
        val targetWidth = (image.width * scale).toInt()
        val targetHeight = (image.height * scale).toInt()
        g.drawImage(
            image,
            (width - targetWidth) / 2,
            (height - targetHeight) / 2,
            targetWidth,
            targetHeight,
            null,
        )
    }

    private companion object {
        const val ORBIT_DEGREES_PER_PIXEL = 0.4f

        /** Total pointer travel below which a press-and-release counts as a click rather than an orbit. */
        const val CLICK_SLOP_PIXELS = 4f
    }
}
