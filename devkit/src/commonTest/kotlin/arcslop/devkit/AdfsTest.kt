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
    fun aBlankEDiscIsWhatRiscOsFormats() {
        // The first 4K of the disc RISC OS 3.11 wrote with *Format 0 E, disc name 00_00_Wed:
        // the map, its copy and the root directory.
        val map = listOf(0x78, 0x18, 0x82, 0xFF, 0x0A, 0x05, 0x02, 0x02, 0x0F, 0x07, 0x01)
        val record = listOf(0x01, 0x20, 0x05, 0x03, 0x02)
        val size = listOf(0x80, 0x0C, 0x00, 0x29, 0x0A) + ascii("00_00_Wed ")
        val expected = bytes(
            4096,
            0 to map, 0xD to record, 0x15 to size, 0x40 to listOf(2), 0x43 to listOf(0x80), 0x35F to listOf(0x80),
            0x400 to map, 0x40D to record, 0x415 to size, 0x440 to listOf(2), 0x443 to listOf(0x80), 0x75F to listOf(0x80),
            0x801 to ascii("Nick"),
            0xFDA to listOf(3, 2, 0) + ascii("00_00_Wed") + listOf(0x0D),
            0xFF0 to ascii("00_00_Wed") + listOf(0x0D, 0) + ascii("Nick") + listOf(0x90),
        )
        val disc = AdfsE.write(AdfsDisc("00_00_Wed", AdfsDirectory("00_00_Wed", emptyList())), id = 0x0A29)
        assertEquals(AdfsE.IMAGE_SIZE, disc.size)
        assertContentEquals(expected, disc.copyOf(4096))
    }

    @Test
    fun anEDiscReadsBack() {
        val small = ByteArray(300) { (it * 7).toByte() }
        val big = ByteArray(5000) { it.toByte() }
        val inner = ByteArray(1024) { 0x55 }
        val disc = AdfsDisc(
            "Apps",
            AdfsDirectory(
                "Apps",
                listOf(
                    Adfs.typedFile("Small", Adfs.TYPE_TEXT, small),
                    AdfsFile("Big", 0x8000, 0x8000, big, Adfs.READ or Adfs.LOCKED),
                    AdfsDirectory(
                        "!App",
                        listOf(
                            Adfs.typedFile("!Run", 0xFEB, "Run <Obey\$Dir>.!RunImage".encodeToByteArray()),
                            AdfsFile("Empty", 0, 0, ByteArray(0)),
                            AdfsDirectory("Deeper", listOf(AdfsFile("Inner", 0, 0, inner))),
                        ),
                    ),
                ),
            ),
            bootOption = 3,
        )
        val image = Adfs.write(disc, AdfsFormat.E)
        assertEquals(AdfsFormat.E.imageSize, image.size)
        assertContentEquals(image.copyOfRange(0, 1024), image.copyOfRange(1024, 2048), "the map's copy")
        val read = Adfs.read(image)
        assertEquals("Apps", read.name)
        assertEquals(3, read.bootOption)
        assertEquals(listOf("!App", "Big", "Small"), read.root.entries.map { it.name })
        assertContentEquals(small, assertIs<AdfsFile>(read.root["Small"]).data)
        val bigRead = assertIs<AdfsFile>(read.root["Big"])
        assertContentEquals(big, bigRead.data)
        assertEquals(Adfs.READ or Adfs.LOCKED, bigRead.attributes)
        val app = assertIs<AdfsDirectory>(read.root["!App"])
        assertEquals(0xFEB, assertIs<AdfsFile>(app["!Run"]).type)
        assertEquals(0, assertIs<AdfsFile>(app["Empty"]).data.size)
        val deeper = assertIs<AdfsDirectory>(app["Deeper"])
        assertContentEquals(inner, assertIs<AdfsFile>(deeper["Inner"]).data)
    }

    @Test
    fun anEDiscHoldsMoreThanAnL() {
        val files = (1..7).map { AdfsFile("F$it", 0, 0, ByteArray(110_000)) }
        val disc = AdfsDisc("Full", AdfsDirectory("Full", files))
        assertFailsWith<IllegalArgumentException> { Adfs.write(disc, AdfsFormat.L) }
        assertEquals(7, Adfs.read(Adfs.write(disc, AdfsFormat.E)).root.entries.size)
        val tooMany = AdfsDisc("Full", AdfsDirectory("Full", files + AdfsFile("F8", 0, 0, ByteArray(110_000))))
        assertFailsWith<IllegalArgumentException> { Adfs.write(tooMany, AdfsFormat.E) }
    }

    @Test
    fun aHardDiscReadsBack() {
        val inner = "deep".encodeToByteArray()
        val big = ByteArray(70_000) { (it % 251).toByte() }
        val disc = AdfsDisc("Work", AdfsDirectory("Work", listOf(
            AdfsFile("Big", 0x8000, 0x8000, big),
            AdfsDirectory("!App", listOf(Adfs.typedFile("!Run", 0xFEB, "Echo".encodeToByteArray()), AdfsDirectory("Deeper", listOf(AdfsFile("Inner", 0, 0, inner))))),
        )), bootOption = 2)
        val image = AdfsHardDisc.write(disc, cylinders = 20)
        assertEquals(20 * AdfsHardDisc.CYLINDER_SIZE, image.size)
        val read = AdfsHardDisc.read(image)
        assertEquals("Work", read.name)
        assertEquals(2, read.bootOption)
        assertContentEquals(big, assertIs<AdfsFile>(read.root["Big"]).data)
        val deeper = assertIs<AdfsDirectory>(assertIs<AdfsDirectory>(read.root["!App"])["Deeper"])
        assertContentEquals(inner, assertIs<AdfsFile>(deeper["Inner"]).data)
        // The boot block: an empty defect list, the disc record and the check byte FileCore wants.
        val block = image.copyOfRange(0xC00, 0xE00)
        assertEquals(0x20000000, Adfs.getInt(block, 0, 4))
        assertEquals(listOf(8, 32, 4), (0..2).map { block[0x1C0 + it].toInt() })
        assertEquals(0x400, Adfs.getInt(block, 0x1CC, 4))
        assertEquals(AdfsHardDisc.check(block), block[0x1FF].toInt() and 0xFF)
        assertFailsWith<IllegalArgumentException> { AdfsHardDisc.write(disc, cylinders = 1) }
    }

    @Test
    fun badNamesAreRefused() {
        assertFailsWith<IllegalArgumentException> { Adfs.checkName("much too long") }
        assertFailsWith<IllegalArgumentException> { Adfs.checkName("a.b") }
        assertFailsWith<IllegalArgumentException> { Adfs.checkName("") }
        assertEquals("!Boot", Adfs.checkName("!Boot"))
    }
}
