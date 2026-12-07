// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.debugger

import arcslop.cpu.Arm2
import arcslop.cpu.ArmBus
import java.awt.GraphicsEnvironment
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import javax.swing.JFrame
import javax.swing.SwingUtilities
import kotlin.test.Test

/**
 * Paints the window, stopped at a breakpoint, to the PNG named by
 * ARCSLOP_DEBUGGER_PNG, to look at its layout. Needs a display; does nothing
 * without the variable.
 */
class WindowProbeTest {
    @Test
    fun paintTheWindow() {
        val out = System.getenv("ARCSLOP_DEBUGGER_PNG") ?: return
        if (GraphicsEnvironment.isHeadless()) return
        val memory = IntArray(0x4000)
        val cpu = Arm2(object : ArmBus {
            override fun readWord(address: Int) = memory[(address and 0xFFFF) ushr 2]
            override fun readByte(address: Int) = (readWord(address) ushr ((address and 3) * 8)) and 0xFF
            override fun writeWord(address: Int, value: Int) { memory[(address and 0xFFFF) ushr 2] = value }
            override fun writeByte(address: Int, value: Int) {}
            override var privileged = true
        })
        listOf(0xE2811001, 0xEB0003FD, 0xEAFFFFFC, 0xEF000003).forEachIndexed { i, w -> memory[(0x8000 shr 2) + i] = w.toInt() }
        listOf(0xE92D4000, 0xE2822001, 0xE8BD8000).forEachIndexed { i, w -> memory[(0x9000 shr 2) + i] = w.toInt() }
        "Hello from ARM code".forEachIndexed { i, c ->
            val a = 0x8100 + i
            memory[a shr 2] = memory[a shr 2] or (c.code shl ((a and 3) * 8))
        }
        cpu.loadState(List(15) { if (it == 13) 0xF000 else it * 0x11 }, 0x8000, Arm2.USER)
        val session = DebugSession({ memory[(it and 0xFFFF) ushr 2] }, { val c = memory.copyOf(); { c[(it and 0xFFFF) ushr 2] } })
        val queue = ArrayDeque<() -> Unit>()
        var paused = false
        val target = session.target({ queue += it }, { cpu }, { paused = it })
        val names = mapOf(3 to "OS_NewLine")
        lateinit var window: DebuggerWindow
        lateinit var frame: JFrame
        SwingUtilities.invokeAndWait {
            window = DebuggerWindow(target, "Arcslop Debugger", { names[it] }) { frame = it }
            window.labels = mapOf(0x8000 to "start", 0x9000 to "count")
            window.show()
        }
        target.setBreakpoint(0x9004, true)
        repeat(20) {
            while (queue.isNotEmpty()) queue.removeFirst()()
            session.tick(cpu, paused, 0)
            if (!paused) {
                if (session.shouldStop(cpu)) {
                    paused = true
                    session.pausedChanged(true)
                } else {
                    cpu.step()
                    session.stepped(cpu)
                }
            }
        }
        Thread.sleep(1500)
        SwingUtilities.invokeAndWait {
            val pane = frame.rootPane
            val image = BufferedImage(pane.width, pane.height, BufferedImage.TYPE_INT_RGB)
            val g = image.createGraphics()
            pane.paint(g)
            g.dispose()
            ImageIO.write(image, "png", File(out))
            frame.dispose()
        }
    }
}
