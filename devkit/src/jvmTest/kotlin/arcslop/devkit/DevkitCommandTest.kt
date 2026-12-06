// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.devkit

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DevkitCommandTest {
    private val directory: File = createTempDirectory("devkit").toFile().apply { deleteOnExit() }

    private fun source(name: String, text: String) = File(directory, name).apply { writeText(text) }

    @Test
    fun buildsSourcesOntoOneDisc() {
        val basic = source("hello.bas", "PRINT \"Hello\"\n")
        val code = source("code.asm", "MOV R0,#65\nSWI \"OS_WriteC\"\nSWI \"OS_Exit\"\n")
        val loader = source("Loader,ffb", "")
        val disc = File(directory, "out.adl")
        val output = mutableListOf<String>()
        runDevkit(listOf(basic.path, code.path, loader.path, "-o", disc.path, "--title", "Mine"), output::add)
        assertTrue(output.single().startsWith("Wrote"), output.joinToString())
        val read = Adfs.read(disc.readBytes())
        assertEquals("Mine", read.name)
        assertEquals(Adfs.TYPE_BASIC, assertIs<AdfsFile>(read.root["hello"]).type)
        assertEquals(Adfs.TYPE_ABSOLUTE, assertIs<AdfsFile>(read.root["code"]).type)
        assertEquals(12, assertIs<AdfsFile>(read.root["code"]).data.size)
        assertEquals(0xFFB, assertIs<AdfsFile>(read.root["Loader"]).type)

        val listing = mutableListOf<String>()
        runDevkit(listOf("--list", disc.path), listing::add)
        assertEquals(4, listing.size, listing.joinToString("\n"))
    }

    @Test
    fun mistakesNameTheFileAndLine() {
        val bad = source("bad.asm", "MOV R0,#1\nB nowhere\n")
        val error = assertFailsWith<BuildError> { runDevkit(listOf(bad.path)) {} }
        assertEquals("${bad.path}:2: No such label or constant: nowhere", error.message)
    }

    @Test
    fun codeElsewhereKeepsItsAddresses() {
        val code = source("high.asm", "P%=&9000\n.entry MOV PC,R14\n")
        val program = Devkit.build(code, exec = "entry")
        assertEquals(null, program.file.type)
        assertEquals(0x9000, program.file.load)
        assertEquals(0x9000, program.file.exec)
    }
}
