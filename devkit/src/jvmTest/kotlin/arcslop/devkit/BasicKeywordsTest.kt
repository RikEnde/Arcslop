// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.devkit

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The keyword table is BASIC V's own, as it lies in the RISC OS 3.11 ROM. */
class BasicKeywordsTest {
    @Test
    fun keywordsMatchTheRom() {
        val directory = System.getProperty("arcslop.romDirectory") ?: "roms"
        val rom = File(directory, "riscos311.rom").readBytes()
        // Each entry is the keyword's letters, its token (&7F or more) and its flags.
        val start = rom.indexOf("AND".encodeToByteArray() + byteArrayOf(0x80.toByte(), 0x02, 'A'.code.toByte()))
        assertTrue(start >= 0, "No keyword table in the ROM")
        val table = mutableListOf<Triple<String, Int, Int>>()
        var i = start
        while (table.lastOrNull()?.first != "WIDTH") {
            var j = i
            while (rom[j].toInt() and 0xFF < 0x7F) j++
            table += Triple(rom.decodeToString(i, j), rom[j].toInt() and 0xFF, rom[j + 1].toInt() and 0xFF)
            i = j + 2
        }
        assertEquals(table, BasicKeywords.all.map { Triple(it.text, it.token, it.flags) })
    }

    private fun ByteArray.indexOf(pattern: ByteArray): Int =
        (0..size - pattern.size).firstOrNull { at -> pattern.indices.all { this[at + it] == pattern[it] } } ?: -1
}
