// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.archimedes

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** RISC OS 3.11 on an A310, from power-on with blank CMOS RAM. */
class RomBootTest {
    @Test
    fun bootsToTheDesktopWithTheIconBar() {
        val machine = freshMachine()
        machine.boot(20.0)
        machine.savePicture("desktop")
        // Mode 12's 640 x 256 in a border, each line drawn twice.
        assertEquals(832, machine.vidc.frameWidth)
        assertEquals(576, machine.vidc.frameHeight)
        // The icon bar: a light grey strip across the bottom of the display.
        val row = machine.vidc.frameHeight - 40
        val iconBarGrey = 0xDDDDDD
        val grey = (100 until 700).count { machine.vidc.pixels[row * Vidc.WIDTH + it] == iconBarGrey }
        assertTrue(grey > 400, "only $grey icon bar pixels on row $row")
        // The desktop background above it, mid grey.
        assertEquals(0x777777, machine.vidc.pixels[200 * Vidc.WIDTH + 200])
    }

    @Test
    fun deleteAtPowerOnWritesTheDefaultConfiguration() {
        val machine = freshMachine()
        machine.boot(6.0)
        assertTrue(machine.cmos.data.drop(0x10).any { it != 0.toByte() }, "CMOS RAM still blank")
        assertTrue(machine.cmos.changes > 0)
    }
}
