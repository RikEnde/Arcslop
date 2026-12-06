// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.devkit

import arcslop.cpu.Disassembler
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AssemblerTest {
    private fun words(assembly: Assembly): List<Int> =
        (0 until assembly.code.size / 4).map { i ->
            (0 until 4).fold(0) { word, b -> word or ((assembly.code[i * 4 + b].toInt() and 0xFF) shl (8 * b)) }
        }

    /** Each line assembles to one word that the disassembler prints as [expected] (the line itself by default). */
    private fun roundTrip(vararg lines: Pair<String, String?>) {
        val assembly = Assembler.assemble(lines.joinToString("\n") { it.first })
        val words = words(assembly)
        assertEquals(lines.size, words.size)
        for ((i, line) in lines.withIndex()) {
            val text = Disassembler.disassemble(words[i], assembly.start + 4 * i)
            assertEquals(line.second ?: line.first, text, "for ${line.first}")
        }
    }

    private fun same(line: String) = line to null

    @Test
    fun dataProcessingMatchesTheDisassembler() = roundTrip(
        "MOV R0,#1" to "MOV R0,#&1", same("MOVS PC,R14"), same("ADD R1,R2,R3"), same("ADDEQS R1,R2,#&FF000000"),
        same("SUB R4,R5,R6,LSL #2"), "RSB R0,R0,#0" to "RSB R0,R0,#&0", same("ORR R0,R0,R1,ROR R2"), same("BIC R3,R3,#&FC000003"),
        "CMP R0,#10" to "CMP R0,#&A", "TEQP PC,#3" to "TEQP PC,#&3", same("CMN R1,R2,ASR #32"), same("MVNNE R0,R1,RRX"),
        "mov r0, r1, lsl#3" to "MOV R0,R1,LSL #3", "ADDSNE R0,R0,#4" to "ADDNES R0,R0,#&4",
        "MOV R0,R1,ASL #1" to "MOV R0,R1,LSL #1", "AND LR,SP,PC" to "AND R14,R13,PC",
        "ADC R0,R1,#%1010" to "ADC R0,R1,#&A", "EOR R0,R0,#1<<31" to "EOR R0,R0,#&80000000",
    )

    @Test
    fun multiplyAndTransfersMatchTheDisassembler() = roundTrip(
        same("MUL R0,R1,R2"), same("MLAS R3,R4,R5,R6"), same("LDR R0,[R1]"), "STRB R0,[R1,#4]!" to "STRB R0,[R1,#&4]!",
        "LDR R0,[R1],#-8" to "LDR R0,[R1],#-&8", same("LDR R2,[R3,-R4,LSL #2]"), "STRT R0,[R1],#4" to "STRT R0,[R1],#&4", same("LDREQB R0,[R1],R2"),
        "LDRBT R0,[R1],#1" to "LDRBT R0,[R1],#&1", "LDR R0,[R1,#&10]" to "LDR R0,[R1,#&10]",
        same("LDMFD R13!,{R0-R3,PC}^"), same("STMFD R13!,{R4,R5,R14}"), same("LDMIA R0,{R1}"), same("STMIB R0!,{R1-R12}"),
        "LDMNEEA R13!,{R0,R2}" to "LDMNEEA R13!,{R0,R2}",
    )

    @Test
    fun branchesAddressesAndSwis() {
        val assembly = Assembler.assemble(
            """
            .start  B later
                    BLEQ start
                    BLE start
                    ADR R0,text
                    SWI "OS_WriteC"
                    SWI "XOS_Write0"
                    SWI OS_NewLine
                    SWI &400C0
                    LDR R1,word
            .later  MOV PC,R14
            .word   EQUD &12345678
            .text   EQUS "Hi" : EQUB 0 : ALIGN
            .after  DCD after
            """.trimIndent(),
        )
        assertEquals(0x8000, assembly.start)
        val listing = words(assembly).mapIndexed { i, w -> Disassembler.disassemble(w, 0x8000 + 4 * i) }
        assertEquals(
            listOf(
                "B &8024", "BLEQ &8000", "BLE &8000", "ADD R0,PC,#&18", "SWI &0", "SWI &20002", "SWI &3", "SWI &400C0",
                "LDR R1,&8028", "MOV PC,R14",
            ),
            listing.take(10),
        )
        assertEquals(0x12345678, words(assembly)[10])
        assertEquals("Hi", assembly.code.decodeToString(0x2C, 0x2E))
        assertEquals(0x8030, assembly.symbols["after"])
        assertEquals(0x8030, words(assembly)[12])
    }

    @Test
    fun immediatesAreRotatedBytes() {
        assertEquals(0x0FF, Assembler.encodeImmediate(0xFF))
        assertEquals(0x4FF, Assembler.encodeImmediate(0xFF000000.toInt()))
        assertEquals(0x1FF, Assembler.encodeImmediate(0xC000003F.toInt()))
        assertEquals(null, Assembler.encodeImmediate(0x101))
    }

    @Test
    fun mistakesNameTheLine() {
        fun error(source: String) = assertFailsWith<SourceError> { Assembler.assemble(source) }
        assertEquals(2, error("MOV R0,#1\nMOV R0,#&101").line)
        assertTrue(error("B nowhere").reason.contains("nowhere"))
        assertTrue(error("EQUB 1\nMOV R0,R1").reason.contains("ALIGN"))
        assertTrue(error("FROB R0").reason.contains("Not an instruction"))
        assertTrue(error("MUL R0,R0,R1").reason.contains("differ"))
        assertTrue(error("SWI \"Wimp_Initialise\"").reason.contains("number"))
        assertTrue(error("LDR R0,[R1,#4096]").reason.contains("range"))
    }
}
