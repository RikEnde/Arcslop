// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.devkit

import arcslop.archimedes.ArcKey
import arcslop.archimedes.ArcMachine
import arcslop.archimedes.HostPointer
import arcslop.archimedes.Vidc
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** RISC OS 3.11's pointer, put where the host's is. */
class HostPointerRomTest {
    private fun ArcMachine.mouseX() = memc.peekWord(0x5B4)
    private fun ArcMachine.mouseY() = memc.peekWord(0x5B8)

    /** Pixels above the icon bar that aren't the desktop's grey. */
    private fun ArcMachine.windowPixels(): Int {
        val grey = vidc.pixels[100 * Vidc.WIDTH + 400]
        var count = 0
        for (y in 40 until 440) for (x in 100 until 730) if (vidc.pixels[y * Vidc.WIDTH + x] != grey) count++
        return count
    }

    @Test
    fun theWimpSeesThePointerWhereItIsPut() {
        val machine = desktop()
        // Mode 12 on a TV: 640 x 256 pixels, line-doubled, in an 832 x 576 frame with the border.
        assertEquals(listOf(96, 32, 640, 512), with(machine.vidc) { listOf(displayLeft, displayTop, displayWidth, displayHeight) })

        assertTrue(HostPointer.moveTo(machine, 300.0, 200.0))
        machine.runForSeconds(0.1)
        // Column 204, row 84 of 256: two OS units a column, four a row, counted up from the bottom.
        assertEquals(408, machine.mouseX())
        assertEquals((255 - 84) * 4, machine.mouseY())

        // A click on the Apps icon opens its directory.
        val before = machine.windowPixels()
        assertTrue(HostPointer.moveTo(machine, 178.0, 510.0))
        machine.runForSeconds(0.1)
        machine.keyboard.press(ArcKey.SELECT)
        machine.keyboardChanged()
        machine.runForSeconds(0.1)
        machine.keyboard.release(ArcKey.SELECT)
        machine.keyboardChanged()
        machine.runForSeconds(1.0)
        assertTrue(machine.windowPixels() > before + 10_000, "No window opened")
    }

    @Test
    fun offThePictureIsTheEdge() {
        val machine = desktop()
        HostPointer.moveTo(machine, -50.0, 1000.0)
        machine.runForSeconds(0.1)
        assertEquals(0, machine.mouseX())
        assertEquals(0, machine.mouseY())
        HostPointer.moveTo(machine, 2000.0, -10.0)
        machine.runForSeconds(0.1)
        assertEquals(1278, machine.mouseX())
        assertEquals(1020, machine.mouseY())
    }
}
