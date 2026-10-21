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
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSlider
import javax.swing.JTree
import javax.swing.Timer
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import kotlin.math.exp

/**
 * Everything the Swing side may read or write. The render loop runs on the GL thread and publishes a fresh
 * [image] every frame; the UI only ever writes plain floats/ints that the loop picks up next frame, and
 * structural changes (clip switches) go through [clipEpoch] so the GL thread performs them.
 */
class EditorUiState {
    @Volatile var image: BufferedImage? = null
    @Volatile var clipIndex: Int = -1
    @Volatile var clipEpoch: Int = 0
    @Volatile var playing: Boolean = true
    /** Milliseconds written by the UI on a scrub; the GL thread consumes it and resets to -1. */
    @Volatile var seekSeconds: Float = -1f
    @Volatile var time: Float = 0f
    @Volatile var duration: Float = 0f
    @Volatile var yawDeg: Float = GlbEditorSession.DEFAULT_YAW
    @Volatile var pitchDeg: Float = GlbEditorSession.DEFAULT_PITCH
    @Volatile var distance: Float = 3f
    @Volatile var targetY: Float = 0.9f
    @Volatile var running: Boolean = true
}

/** The editor's frame: viewport, clip picker, transport and the scene hierarchy. Construct on the EDT. */
class EditorWindow(
    private val session: GlbEditorSession,
    private val state: EditorUiState,
) : JFrame("glTF 动画编辑器 — ${session.modelName}") {
    private var syncingSlider = false
    private val slider = JSlider(0, 1000, 0)
    private val timeLabel = JLabel("0.00 / 0.00 s")
    private val playButton = JButton("暂停")
    private val boneLabel = JLabel("未选择骨骼")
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
        contentPane.add(buildSidePanel(), BorderLayout.EAST)

        uiTimer = Timer(50) {
            if (!slider.valueIsAdjusting && state.duration > 0f) {
                syncingSlider = true
                slider.value = ((state.time / state.duration) * 1000f).toInt().coerceIn(0, 1000)
                syncingSlider = false
            }
            timeLabel.text = "%.2f / %.2f s".format(state.time, state.duration)
            if (state.playing != (playButton.text == "暂停")) playButton.text = if (state.playing) "暂停" else "播放"
        }.apply { start() }

        addWindowListener(object : WindowAdapter() {
            override fun windowClosed(e: WindowEvent) {
                uiTimer.stop()
            }
        })

        pack()
        setLocationRelativeTo(null)
        isVisible = true
    }

    private fun buildSidePanel(): JPanel {
        val panel = JPanel()
        panel.layout = BoxLayout(panel, BoxLayout.Y_AXIS)
        panel.border = BorderFactory.createEmptyBorder(10, 10, 10, 10)
        panel.preferredSize = Dimension(300, 680)

        fun heading(text: String) = JLabel(text).apply {
            alignmentX = LEFT_ALIGNMENT
            font = font.deriveFont(font.size2D + 1f)
            border = BorderFactory.createEmptyBorder(10, 0, 4, 0)
        }

        fun row(component: JPanel) = component.apply { alignmentX = LEFT_ALIGNMENT }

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
        panel.add(row(transport))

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
        val resetView = JButton("复位视角").apply {
            alignmentX = LEFT_ALIGNMENT
            addActionListener {
                state.yawDeg = GlbEditorSession.DEFAULT_YAW
                state.pitchDeg = GlbEditorSession.DEFAULT_PITCH
                state.distance = session.suggestedDistance()
                state.targetY = session.suggestedTargetY()
            }
        }
        panel.add(resetView)
        panel.add(JLabel("左键拖动旋转 · 滚轮缩放").apply {
            alignmentX = LEFT_ALIGNMENT
            foreground = Color.GRAY
        })

        panel.add(heading("骨骼"))
        val tree = buildBoneTree()
        val scroll = JScrollPane(tree).apply {
            alignmentX = LEFT_ALIGNMENT
            preferredSize = Dimension(280, 300)
            maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
        }
        panel.add(scroll)
        boneLabel.alignmentX = LEFT_ALIGNMENT
        panel.add(boneLabel)

        panel.add(Box.createVerticalGlue())
        return panel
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
        return JTree(DefaultTreeModel(root)).apply {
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
                boneLabel.text = if (bone == null) "未选择骨骼" else "${bone.label}  #${bone.nodeIndex}"
            }
        }
    }

    private class BoneNode(val row: BoneRow) {
        override fun toString(): String =
            if (row.nodeIndex >= 0) "${row.label}  #${row.nodeIndex}" else row.label
    }
}

/** Draws the latest frame and turns mouse gestures into orbit/zoom values in [state]. */
private class ViewportPanel(private val state: EditorUiState) : JPanel() {
    private var lastX = 0
    private var lastY = 0

    init {
        background = Color(0x1A, 0x1A, 0x20)
        preferredSize = Dimension(660, 680)
        addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                lastX = e.x
                lastY = e.y
            }
        })
        addMouseMotionListener(object : MouseAdapter() {
            override fun mouseDragged(e: MouseEvent) {
                val dx = e.x - lastX
                val dy = e.y - lastY
                lastX = e.x
                lastY = e.y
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
    }
}
