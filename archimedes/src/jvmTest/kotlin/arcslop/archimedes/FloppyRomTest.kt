// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.archimedes

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** ADFS on the 1772, driven from RISC OS's command line. */
class FloppyRomTest {
    /** At the desktop, F12 opens a command line at the bottom of the screen. */
    private fun commandLine(machine: ArcMachine) {
        machine.boot(20.0)
        machine.tap(ArcKey.F12)
        machine.runForSeconds(0.5)
    }

    @Test
    fun formatAndSaveToABlankDisc() {
        val machine = freshMachine()
        val disc = FloppyDisc.blank()
        machine.fdc.drives[0] = disc
        commandLine(machine)
        machine.type("format 0 L\n")
        machine.runForSeconds(1.0)
        machine.type("y")
        // 160 tracks at about 0.7 s each, then the free space map and root directory.
        var waited = 0
        while (disc.sectors(1, 79).isEmpty() && waited < 200) {
            machine.runForSeconds(5.0)
            waited += 5
        }
        machine.runForSeconds(10.0)
        machine.savePicture("format")
        assertTrue(disc.sectors(0, 79).size == 16 && disc.sectors(1, 79).size == 16, "not formatted: ${disc.sectors(1, 79).size}")
        // Save the first 4 KiB of the ROM, and look for it on the disc.
        machine.type("save :0.Test 3800000 +1000\n")
        machine.runForSeconds(6.0)
        machine.savePicture("save")
        val rom = loadRom().copyOfRange(0, 0x1000)
        // L format counts its sectors along side 0, then side 1 (unlike the
        // interleaved .adl image), so a file is contiguous in that order.
        val logical = (0..1).flatMap { side ->
            (0 until 80).flatMap { track -> disc.sectors(side, track).sortedBy { it.number }.map { it.data } }
        }.fold(ByteArray(0)) { all, data -> all + data }
        val found = (0..logical.size - rom.size step 256).any { logical.copyOfRange(it, it + rom.size).contentEquals(rom) }
        assertTrue(found, "the saved file isn't on the disc")
    }

    /** Not a check: shows *Cat of a disc image at the command line. Run with PROBE_DISC=file. */
    @Test
    fun catalogue() {
        val path = System.getenv("PROBE_DISC") ?: return
        val machine = freshMachine()
        machine.fdc.drives[0] = FloppyDisc.fromImage(File(path).readBytes())
        commandLine(machine)
        machine.type(System.getenv("PROBE_TYPE") ?: "cat :0\n")
        machine.runForSeconds((System.getenv("PROBE_WAIT") ?: "6").toDouble())
        println("Saved " + machine.savePicture("catalogue").absolutePath)
    }
}
