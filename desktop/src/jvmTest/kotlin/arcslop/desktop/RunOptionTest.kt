// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.desktop

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class RunOptionTest {
    private val roms = File(System.getProperty("arcslop.romDirectory") ?: "roms")

    @Test
    fun runBuildsTheSourceAndRunsItFromTheCommandLine() {
        val source = File(createTempDirectory("arcslop").toFile(), "red.bas")
        source.writeText("MODE 12\nGCOL 1\nRECTANGLE FILL 0,0,1279,1023\nREPEAT UNTIL FALSE\n")
        val options = Options.parse(arrayOf("--run", source.path, "--roms", roms.path, "--seconds", "28", "--no-sound"))
        val machine = runHeadless(Roms.load(roms), options)
        val vidc = machine.vidc
        val middle = vidc.pixels[vidc.frameHeight / 2 * arcslop.archimedes.Vidc.WIDTH + vidc.frameWidth / 2]
        // Colour 1 in MODE 12 is red.
        assertEquals(0xFF0000, middle and 0xF0F0F0 or 0x0F0000, "the middle is %06X".format(middle))
        assertTrue(machine.fdc.drives[0] != null)
    }

    @Test
    fun runTakesNoOtherDiscOrText() {
        assertFailsWith<IllegalArgumentException> { Options.parse(arrayOf("--run", "a.bas", "--type", "x")) }
        assertEquals("cat\n", Options.parse(arrayOf("--type", "cat\\n")).typeText)
    }
}
