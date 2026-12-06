// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.devkit

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class AdfsTest {
    private fun bytes(size: Int, vararg parts: Pair<Int, List<Int>>): ByteArray {
        val out = ByteArray(size)
        for ((offset, values) in parts) values.forEachIndexed { i, v -> out[offset + i] = v.toByte() }
        return out
    }

    private fun ascii(text: String) = text.map { it.code }

    @Test
    fun mapCheckBytesAreRiscOss() {
        // The free space map RISC OS 3.11 wrote with *Format 0 L, disc name 00_00_Wed.
        val map = bytes(
            512,
            0 to listOf(7, 0, 0), 0xF7 to ascii("0_0Wd"), 0xFC to listOf(0, 0x0A, 0),
            0x100 to listOf(0xF9, 0x09, 0), 0x1F6 to ascii("00_e"), 0x1FB to listOf(0x18, 0x22, 0, 3),
        )
        assertEquals(0x8C, Adfs.mapCheck(map, 0))
        assertEquals(0x64, Adfs.mapCheck(map, 256))
    }

    @Test
    fun directoryCheckByteIsRiscOss() {
        // A directory RISC OS 3.11 wrote with *CDir and *Save: Dir, holding Inner.
        val directory = bytes(
            0x500,
            0 to listOf(1) + ascii("Hugo"),
            5 to listOf(0xC9, 0xEE, 0x6E, 0x65, 0x72, 0x0D, 0, 0, 0, 0) +
                listOf(0, 0x10, 0x80, 3, 0, 0x10, 0x80, 3, 0, 3, 0, 0, 0x1C, 0, 0, 1),
            0x4CC to ascii("Dir") + listOf(0x0D), 0x4D6 to listOf(2), 0x4D9 to ascii("Dir") + listOf(0x0D),
            0x4FA to listOf(1) + ascii("Hugo"),
        )
        assertEquals(0x04, Adfs.directoryCheck(directory, 1))
    }

    @Test
    fun aWrittenDiscReadsBack() {
        val program = byteArrayOf(0x0D, 0, 10, 5, 0xF1.toByte(), 0x0D, 0xFF.toByte())
        val big = ByteArray(1000) { it.toByte() }
        val disc = AdfsDisc(
            "Test",
            AdfsDirectory(
                "Test",
                listOf(
                    Adfs.typedFile("Prog", Adfs.TYPE_BASIC, program, time = 0x1234567890L),
                    AdfsFile("Code", 0x9000, 0x9004, big),
                    AdfsDirectory("Sub", listOf(AdfsFile("Empty", 0, 0, ByteArray(0)))),
                ),
            ),
            bootOption = 2,
        )
        val read = Adfs.read(Adfs.write(disc))
        assertEquals("Test", read.name)
        assertEquals(2, read.bootOption)
        assertEquals(listOf("Code", "Prog", "Sub"), read.root.entries.map { it.name })
        val prog = assertIs<AdfsFile>(read.root["prog"])
        assertEquals(Adfs.TYPE_BASIC, prog.type)
        assertEquals(0xFFFFFB12.toInt(), prog.load)
        assertEquals(0x34567890, prog.exec)
        assertContentEquals(program, prog.data)
        val code = assertIs<AdfsFile>(read.root["Code"])
        assertEquals(0x9000, code.load)
        assertContentEquals(big, code.data)
        val sub = assertIs<AdfsDirectory>(read.root["Sub"])
        assertEquals(0, assertIs<AdfsFile>(sub["Empty"]).data.size)
    }

    @Test
    fun badNamesAreRefused() {
        assertFailsWith<IllegalArgumentException> { Adfs.checkName("much too long") }
        assertFailsWith<IllegalArgumentException> { Adfs.checkName("a.b") }
        assertFailsWith<IllegalArgumentException> { Adfs.checkName("") }
        assertEquals("!Boot", Adfs.checkName("!Boot"))
    }
}
