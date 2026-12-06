// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.devkit

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class BasicTokeniserTest {
    private fun line(text: String): List<Int> = BasicTokeniser.tokeniseLine(text).map { it.toInt() and 0xFF }

    private fun bytes(text: String): List<Int> = text.map { it.code }

    @Test
    fun keywordsBecomeTokens() {
        assertEquals(listOf(0xF1) + bytes("X"), line("PRINTX"))
        assertEquals(listOf(0xF1, 0x20) + bytes("\"PRINT\""), line("PRINT \"PRINT\""))
        assertEquals(bytes("COUNTER"), line("COUNTER"))
        assertEquals(bytes("print"), line("print"))
        assertEquals(listOf(0xF1) + bytes("1"), line("P.1"))
    }

    @Test
    fun twoByteKeywordsHaveTheirPrefix() {
        assertEquals(listOf(0xC8, 0x95) + bytes(" X<3"), line("WHILE X<3"))
        assertEquals(listOf(0xCE), line("ENDWHILE"))
        assertEquals(bytes("X=") + listOf(0xC6, 0x8E) + bytes("(A())"), line("X=SUM(A())"))
        assertEquals(listOf(0xC8, 0x99) + bytes(" 0"), line("SYS 0"))
        assertEquals(listOf(0xC7, 0x94), line("LIST"))
    }

    @Test
    fun pseudoVariablesAtTheStartOfAStatementAreAssigned() {
        assertEquals(listOf(0xD1) + bytes("=0:") + bytes("X=") + listOf(0x91), line("TIME=0:X=TIME"))
    }

    @Test
    fun lineNumbersAfterGotoAreEncoded() {
        assertEquals(listOf(0xE5, 0x8D, 0x44, 0x64, 0x40), line("GOTO100"))
    }

    @Test
    fun procNamesStayAsTheyAre() {
        assertEquals(listOf(0xF2) + bytes("PRINTIT"), line("PROCPRINTIT"))
    }

    @Test
    fun programsAreNumberedInTens() {
        val program = BasicTokeniser.tokenise("PRINT\nPRINT\n")
        assertEquals(listOf(0x0D, 0, 10, 5, 0xF1, 0x0D, 0, 20, 5, 0xF1, 0x0D, 0xFF), program.map { it.toInt() and 0xFF })
    }

    @Test
    fun lineNumbersMustGoUp() {
        assertFailsWith<SourceError> { BasicTokeniser.tokenise("20 PRINT\n10 PRINT") }
    }
}
