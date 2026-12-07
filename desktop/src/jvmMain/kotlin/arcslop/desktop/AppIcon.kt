// SPDX-FileCopyrightText: 2026 The Beebslop contributors
// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.desktop

import java.awt.Color
import java.awt.Image
import java.awt.RenderingHints
import java.awt.Shape
import java.awt.Taskbar
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO
import javax.swing.JFrame

/**
 * The application icon: the A of the Archimedes logo on its blue, as a
 * rounded square. The A is a white right-angled triangle with a stripe down
 * its sloping side and a bar down its upright, filled red at the top and
 * yellow below, the two parted by a white band with curved edges. Drawn as
 * shapes at each size, so it stays sharp. Adapted from Beebslop's `AppIcon`.
 *
 * The shapes are in the logo's own units: the A is [A_WIDTH] x [A_HEIGHT],
 * y down.
 */
object AppIcon {
    val BLUE = Color(0x019ADE)
    val RED = Color(0xF6564A)
    val YELLOW = Color(0xF2CE2E)

    private const val A_WIDTH = 407.0
    private const val A_HEIGHT = 474.0

    /** The outer slope: x at the top of the A, and how far it moves left per unit down. */
    private const val SLOPE_TOP = 367.0
    private const val SLOPE = 0.775

    /** The width of the white stripe along the slope, across. */
    private const val STRIPE = 43.7

    /** The left edge of the white bar down the right. */
    private const val BAR = 373.0

    /** The bottom of the red and the top of the yellow: parabolas, lowest-highest at x = 290 and 287. */
    private fun redBottom(x: Double) = 199 + 0.0035 * (x - 290) * (x - 290)
    private fun yellowTop(x: Double) = 233 + 0.0042 * (x - 287) * (x - 287)

    /** The inner edge of the stripe: x at height [y]. */
    private fun inner(y: Double) = SLOPE_TOP + STRIPE - SLOPE * y

    /** Where [curve] meets the stripe's inner edge, by bisection. */
    private fun meet(curve: (Double) -> Double): Double {
        var lo = 0.0
        var hi = BAR
        repeat(60) {
            val mid = (lo + hi) / 2
            // Left of the meeting point the curve is below the edge's height there.
            if (inner(curve(mid)) > mid) lo = mid else hi = mid
        }
        return lo
    }

    private fun Path2D.curve(from: Double, to: Double, curve: (Double) -> Double) {
        val steps = 48
        for (i in 0..steps) {
            val x = from + (to - from) * i / steps
            lineTo(x, curve(x))
        }
    }

    private val white: Shape = Path2D.Double().apply {
        moveTo(0.0, A_HEIGHT)
        lineTo(SLOPE_TOP, 0.0)
        lineTo(A_WIDTH, 0.0)
        lineTo(A_WIDTH, A_HEIGHT)
        closePath()
    }

    private val red: Shape = Path2D.Double().apply {
        val apex = (SLOPE_TOP + STRIPE - BAR) / SLOPE
        moveTo(BAR, apex)
        lineTo(BAR, redBottom(BAR))
        curve(BAR, meet(::redBottom), ::redBottom)
        closePath()
    }

    private val yellow: Shape = Path2D.Double().apply {
        val left = meet(::yellowTop)
        moveTo(left, yellowTop(left))
        curve(left, BAR, ::yellowTop)
        lineTo(BAR, A_HEIGHT)
        lineTo(inner(A_HEIGHT), A_HEIGHT)
        closePath()
    }

    /** The icon at [size] x [size] pixels: the A, 3/4 of the height, centred on a blue rounded square. */
    fun render(size: Int): BufferedImage {
        val image = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        g.color = BLUE
        val corner = size * 0.36
        g.fill(RoundRectangle2D.Double(0.0, 0.0, size.toDouble(), size.toDouble(), corner, corner))
        val scale = size * 0.75 / A_HEIGHT
        g.translate((size - A_WIDTH * scale) / 2, (size - A_HEIGHT * scale) / 2)
        g.scale(scale, scale)
        g.color = Color.WHITE
        g.fill(white)
        g.color = RED
        g.fill(red)
        g.color = YELLOW
        g.fill(yellow)
        g.dispose()
        return image
    }

    /** The icon as PNG bytes at [size] x [size] pixels. */
    fun png(size: Int): ByteArray =
        ByteArrayOutputStream().also { ImageIO.write(render(size), "png", it) }.toByteArray()

    /**
     * Writes the icon for a packaged app: .icns (macOS), .ico (Windows) or .png
     * (Linux), chosen by [file]'s extension. Both containers hold PNG images.
     */
    fun writeFile(file: File) {
        val bytes = when (file.extension.lowercase()) {
            "icns" -> icns()
            "ico" -> ico()
            "png" -> png(512)
            else -> throw IllegalArgumentException("Unknown icon type: ${file.name}")
        }
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
    }

    /** Apple icon image: a big-endian "icns" header, then typed PNG entries. */
    private fun icns(): ByteArray {
        // ic11-ic14 and ic10 are the Retina (@2x) versions of 16, 32, 128, 256 and 512.
        // Not icp6: iconutil reads it as 48 pixels.
        val types = listOf(
            "icp4" to 16, "icp5" to 32, "ic07" to 128, "ic08" to 256, "ic09" to 512,
            "ic11" to 32, "ic12" to 64, "ic13" to 256, "ic14" to 512, "ic10" to 1024,
        )
        val entries = ByteArrayOutputStream()
        val out = DataOutputStream(entries)
        for ((type, size) in types) {
            val data = png(size)
            out.writeBytes(type)
            out.writeInt(8 + data.size)
            out.write(data)
        }
        val file = ByteArrayOutputStream()
        DataOutputStream(file).apply {
            writeBytes("icns")
            writeInt(8 + entries.size())
            write(entries.toByteArray())
        }
        return file.toByteArray()
    }

    /** Windows icon: a little-endian directory of PNG images (Vista and later). */
    private fun ico(): ByteArray {
        val images = listOf(16, 32, 48, 64, 128, 256).map { it to png(it) }
        val header = ByteBuffer.allocate(6 + 16 * images.size).order(ByteOrder.LITTLE_ENDIAN)
        header.putShort(0).putShort(1).putShort(images.size.toShort())
        var offset = header.capacity()
        for ((size, data) in images) {
            header.put((size % 256).toByte()).put((size % 256).toByte()) // 0 means 256
            header.put(0).put(0).putShort(1).putShort(32)
            header.putInt(data.size).putInt(offset)
            offset += data.size
        }
        return ByteArrayOutputStream().apply {
            write(header.array())
            for ((_, data) in images) write(data)
        }.toByteArray()
    }

    /** Window icons (title bar, Windows taskbar, Linux docks) and the macOS Dock icon. */
    fun install(frame: JFrame) {
        frame.iconImages = listOf(16, 32, 64, 128, 256).map(::render)
        try {
            val taskbar = Taskbar.getTaskbar()
            if (taskbar.isSupported(Taskbar.Feature.ICON_IMAGE)) taskbar.iconImage = render(512) as Image
        } catch (_: UnsupportedOperationException) {
            // No taskbar on this platform; window icons are enough.
        } catch (_: SecurityException) {
        }
    }
}
