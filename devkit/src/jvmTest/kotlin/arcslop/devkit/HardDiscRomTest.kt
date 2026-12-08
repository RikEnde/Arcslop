// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.devkit

import arcslop.archimedes.ArcMachine
import arcslop.archimedes.ArcModel
import arcslop.archimedes.Cmos
import arcslop.archimedes.HardDisc
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/** RISC OS 3.11's ADFS and the A440/1's hard disc controller, with discs the devkit makes. */
class HardDiscRomTest {
    private val rom = File(System.getProperty("arcslop.romDirectory") ?: "roms", "riscos311.rom").readBytes()

    /** An A440/1 at the desktop, configured as from the factory, with [image] as drive :4. */
    private fun a440(image: ByteArray): Pair<ArcMachine, HardDisc> {
        val disc = HardDisc(image)
        val machine = ArcMachine(rom, ArcModel.A440_1, Cmos.defaults(rom, ArcModel.A440_1))
        machine.hdc!!.drives[0] = disc
        machine.runForSeconds(20.0)
        return machine to disc
    }

    @Test
    fun riscOsUsesADevkitHardDisc() {
        // BASIC on the hard disc reads a file a directory down, makes a directory and writes there,
        // and writes to the devkit's directory: RISC OS makes old directories, the devkit new ones.
        val program = Adfs.typedFile("Hello", Adfs.TYPE_BASIC, BasicTokeniser.tokenise(
            """
            X%=OPENIN("ADFS::4.$.Docs.Inner")
            A$=GET$#X%
            CLOSE#X%
            OSCLI("CDir ADFS::4.$.New")
            X%=OPENOUT("ADFS::4.$.New.Out")
            BPUT#X%,A$+"!"
            CLOSE#X%
            X%=OPENOUT("ADFS::4.$.Docs.Out2")
            BPUT#X%,"Two"
            CLOSE#X%
            """.trimIndent(),
        ))
        val docs = AdfsDirectory("Docs", listOf(Adfs.typedFile("Inner", Adfs.TYPE_TEXT, "Inside".encodeToByteArray())))
        val (machine, disc) = a440(AdfsHardDisc.write(AdfsDisc("Work", AdfsDirectory("Work", listOf(program, docs)))))
        machine.command("Run ADFS::4.$.Hello")
        machine.runForSeconds(5.0)
        machine.savePicture("hard-disc")
        val read = AdfsHardDisc.read(disc.data)
        assertEquals("Work", read.name)
        val out = assertIs<AdfsFile>(assertNotNull(assertIs<AdfsDirectory>(read.root["New"])["Out"], "BASIC wrote no New.Out"))
        assertEquals("Inside!\n", out.data.decodeToString())
        val two = assertIs<AdfsFile>(assertNotNull(assertIs<AdfsDirectory>(read.root["Docs"])["Out2"], "BASIC wrote no Docs.Out2"))
        assertEquals("Two\n", two.data.decodeToString())
    }

    @Test
    fun bigFilesCrossCylinders() {
        // 200K is more than six cylinders: RISC OS loads it, and saves it again under another name.
        val big = ByteArray(200_000) { (it * 31 + it / 256).toByte() }
        val image = AdfsHardDisc.write(AdfsDisc("Big", AdfsDirectory("Big", listOf(AdfsFile("In", 0x20000, 0x20000, big)))))
        val (machine, disc) = a440(image)
        machine.command("Load ADFS::4.$.In 20000")
        machine.command("Save ADFS::4.$.Out 20000 +${"%X".format(big.size)}")
        machine.runForSeconds(3.0)
        machine.savePicture("hard-disc-big")
        assertContentEquals(big, machine.peekBytes(0x20000, big.size), "loaded")
        val out = assertIs<AdfsFile>(AdfsHardDisc.read(disc.data).root["Out"])
        assertContentEquals(big, out.data, "saved")
    }
}
