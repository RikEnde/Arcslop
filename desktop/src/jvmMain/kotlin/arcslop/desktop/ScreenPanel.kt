// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.desktop

import arcslop.archimedes.ArcKey
import arcslop.archimedes.Vidc
import java.awt.AWTException
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.Robot
import java.awt.Toolkit
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import javax.swing.JPanel
import javax.swing.SwingUtilities

/**
 * Shows the latest picture, scaled to fit with its shape kept and letterboxed
 * in black, and runs the mouse.
 *
 * Over the picture, the Archimedes pointer is where the host's is, and the
 * host's own is hidden. The left button is SELECT, the right MENU and the
 * middle ADJUST.
 *
 * Programs that read the mouse's movement rather than where the pointer is,
 * as some games do, need [captureMouse] instead: the host pointer's movements
 * go to the Archimedes as mouse movements, and it is kept in the middle of
 * the panel so that it never runs into the edge of the screen; where the host
 * won't allow that, movements still go through until it does.
 * [releaseMouse] ends that.
 */
class ScreenPanel(private val emulator: Emulator, private val captureChanged: (Boolean) -> Unit) : JPanel() {
    private val image = BufferedImage(Vidc.WIDTH, Vidc.HEIGHT, BufferedImage.TYPE_INT_RGB)
    private val pixels = (image.raster.dataBuffer as DataBufferInt).data
    private val robot: Robot? = try {
        Robot()
    } catch (e: AWTException) {
        null
    } catch (e: SecurityException) {
        null
    }
    private val blankCursor: Cursor = Toolkit.getDefaultToolkit().createCustomCursor(
        BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB), Point(0, 0), "blank",
    )

    var captured = false
        private set
    private var last: Point? = null
    private var recentring = false

    var scale: Double = 1.0
        set(value) {
            field = value
            preferredSize = Dimension((DEFAULT_WIDTH * value).toInt(), (DEFAULT_HEIGHT * value).toInt())
            revalidate()
        }

    init {
        background = Color.BLACK
        isFocusable = true
        focusTraversalKeysEnabled = false // TAB is an Archimedes key.
        isDoubleBuffered = true
        scale = 1.0
        val mouse = object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                requestFocusInWindow()
                if (!captured) pointAt(e)
                button(e)?.let { emulator.press(it) }
            }

            override fun mouseReleased(e: MouseEvent) {
                button(e)?.let { emulator.release(it) }
            }

            override fun mouseMoved(e: MouseEvent) = moved(e)
            override fun mouseDragged(e: MouseEvent) = moved(e)

            // Leaving the picture leaves the pointer at its edge.
            override fun mouseExited(e: MouseEvent) {
                if (!captured) pointAt(e)
            }
        }
        cursor = blankCursor
        addMouseListener(mouse)
        addMouseMotionListener(mouse)
    }

    private fun button(e: MouseEvent): ArcKey? = when (e.button) {
        MouseEvent.BUTTON1 -> ArcKey.SELECT
        MouseEvent.BUTTON3 -> ArcKey.MENU
        MouseEvent.BUTTON2 -> ArcKey.ADJUST
        else -> null
    }

    fun captureMouse() {
        if (captured) return
        captured = true
        last = null
        recentre()
        captureChanged(true)
    }

    fun releaseMouse() {
        if (!captured) return
        captured = false
        emulator.release(ArcKey.SELECT)
        emulator.release(ArcKey.MENU)
        emulator.release(ArcKey.ADJUST)
        captureChanged(false)
    }

    /** Where the host pointer is over the picture, in the frame's pixels. */
    private fun pointAt(e: MouseEvent) {
        val frameWidth = emulator.frameWidth
        val frameHeight = emulator.frameHeight
        val target = fitRectangle(width, height, frameWidth, frameHeight)
        if (target.width <= 0 || target.height <= 0) return
        emulator.pointTo(
            (e.x - target.x + 0.5) * frameWidth / target.width,
            (e.y - target.y + 0.5) * frameHeight / target.height,
        )
    }

    private fun moved(e: MouseEvent) {
        if (!captured) {
            pointAt(e)
            return
        }
        val here = e.locationOnScreen
        val previous = last
        last = here
        if (recentring) {
            recentring = false
            return
        }
        if (previous != null) {
            val dx = here.x - previous.x
            val dy = here.y - previous.y
            // The Archimedes counts y upwards.
            if (dx != 0 || dy != 0) emulator.moveMouse(dx, -dy)
        }
        val bounds = Rectangle(locationOnScreen, size)
        bounds.grow(-width / 4, -height / 4)
        if (!bounds.contains(here)) recentre()
    }

    private fun recentre() {
        val robot = robot ?: return
        if (!isShowing) return
        val centre = Point(width / 2, height / 2)
        SwingUtilities.convertPointToScreen(centre, this)
        recentring = true
        last = centre
        robot.mouseMove(centre.x, centre.y)
    }

    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        val (frameWidth, frameHeight) = emulator.copyFrame(pixels)
        val target = fitRectangle(width, height, frameWidth, frameHeight)
        (g as Graphics2D).setRenderingHint(
            RenderingHints.KEY_INTERPOLATION,
            RenderingHints.VALUE_INTERPOLATION_BILINEAR,
        )
        g.drawImage(image, target.x, target.y, target.x + target.width, target.y + target.height, 0, 0, frameWidth, frameHeight, null)
    }

    companion object {
        /** Mode 12 and the other standard modes, with their border, line-doubled. */
        const val DEFAULT_WIDTH = 832
        const val DEFAULT_HEIGHT = 576

        /** The largest rectangle with the picture's shape centred in a width x height area. */
        fun fitRectangle(width: Int, height: Int, frameWidth: Int, frameHeight: Int): Rectangle {
            if (frameWidth <= 0 || frameHeight <= 0) return Rectangle(0, 0, width, height)
            val w = minOf(width, (height.toLong() * frameWidth / frameHeight).toInt())
            val h = (w.toLong() * frameHeight / frameWidth).toInt()
            return Rectangle((width - w) / 2, (height - h) / 2, w, h)
        }
    }
}
