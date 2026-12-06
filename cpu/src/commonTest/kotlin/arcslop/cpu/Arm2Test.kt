// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.cpu

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 64 KiB of RAM; addresses at or above [abortFrom] abort. */
class TestBus(private val abortFrom: Int = Int.MAX_VALUE) : ArmBus {
    val memory = ByteArray(0x10000)
    private var aborted = false
    override var privileged = true
    val writes = mutableListOf<Pair<Int, Int>>()

    override fun readWord(address: Int): Int {
        if (address >= abortFrom) return abortAccess()
        val a = address and 0xFFFC
        return (memory[a].toInt() and 0xFF) or ((memory[a + 1].toInt() and 0xFF) shl 8) or
            ((memory[a + 2].toInt() and 0xFF) shl 16) or ((memory[a + 3].toInt() and 0xFF) shl 24)
    }

    override fun readByte(address: Int): Int {
        if (address >= abortFrom) return abortAccess()
        return memory[address and 0xFFFF].toInt() and 0xFF
    }

    override fun writeWord(address: Int, value: Int) {
        if (address >= abortFrom) {
            abortAccess()
            return
        }
        writes += address to value
        val a = address and 0xFFFC
        for (i in 0..3) memory[a + i] = (value ushr (8 * i)).toByte()
    }

    override fun writeByte(address: Int, value: Int) {
        if (address >= abortFrom) {
            abortAccess()
            return
        }
        writes += address to value
        memory[address and 0xFFFF] = value.toByte()
    }

    override fun abort(): Boolean = aborted.also { aborted = false }

    private fun abortAccess(): Int {
        aborted = true
        return 0
    }

    fun poke(address: Int, vararg words: Int) {
        for ((i, word) in words.withIndex()) writeWord(address + 4 * i, word)
        writes.clear()
    }
}

class Arm2Test {
    private val bus = TestBus()
    private val cpu = Arm2(bus)

    /** Put [program] at 0x8000 and start there in [mode], with R0-R14 from [registers]. */
    private fun load(vararg program: Int, mode: Int = Arm2.SVC, status: Int = 0, registers: Map<Int, Int> = emptyMap()) {
        bus.poke(0x8000, *program)
        cpu.loadState(List(15) { registers[it] ?: 0 }, 0x8000, status or mode or Arm2.I_BIT or Arm2.F_BIT)
    }

    private fun run(steps: Int) = repeat(steps) { cpu.step() }

    @Test
    fun resetStartsAtZeroInSupervisorModeWithInterruptsOff() {
        cpu.reset()
        assertEquals(0, cpu.pc)
        assertEquals(Arm2.SVC, cpu.mode)
        assertEquals(Arm2.I_BIT or Arm2.F_BIT or Arm2.SVC, cpu.psr)
        assertTrue(bus.privileged)
    }

    @Test
    fun addAndSubtractSetTheFlags() {
        load(0xE0902001.toInt(), 0xE0502001.toInt(), registers = mapOf(0 to -1, 1 to 1)) // ADDS R2,R0,R1; SUBS R2,R0,R1
        run(1)
        assertEquals(0, cpu.register(2))
        assertEquals("nZCvIF SVC", cpu.state().flags)
        run(1)
        assertEquals(-2, cpu.register(2))
        assertEquals("NzCvIF SVC", cpu.state().flags) // no borrow: C set
    }

    @Test
    fun subtractOverflowAndBorrow() {
        load(0xE1500001.toInt(), registers = mapOf(0 to Int.MIN_VALUE, 1 to 1)) // CMP R0,R1
        run(1)
        assertEquals("nzCVIF SVC", cpu.state().flags)
        load(0xE1500001.toInt(), registers = mapOf(0 to 0, 1 to 1))
        run(1)
        assertEquals("NzcvIF SVC", cpu.state().flags)
    }

    @Test
    fun conditionsSkipInstructions() {
        // MOVS R0,#0; MOVNE R1,#1; MOVEQ R2,#2
        load(0xE3B00000.toInt(), 0x13A01001, 0x03A02002)
        run(3)
        assertEquals(0, cpu.register(1))
        assertEquals(2, cpu.register(2))
        assertEquals(0x800C, cpu.pc)
    }

    @Test
    fun barrelShifter() {
        // MOV R1,R0,LSL #4; MOVS R3,R0,LSR R2; MOV R4,R0,ASR #32; MOVS R5,R0,RRX
        load(0xE1A01200.toInt(), 0xE1B03230.toInt(), 0xE1A04040.toInt(), 0xE1B05060.toInt(),
            registers = mapOf(0 to 0x80000003.toInt(), 2 to 1))
        run(1)
        assertEquals(0x30, cpu.register(1))
        run(1)
        assertEquals(0x40000001, cpu.register(3))
        assertTrue(cpu.psr and Arm2.C_BIT != 0) // bit 0 shifted out
        run(1)
        assertEquals(-1, cpu.register(4))
        run(1)
        assertEquals(0xC0000001.toInt(), cpu.register(5)) // carry came in at the top
        assertTrue(cpu.psr and Arm2.C_BIT != 0)
    }

    @Test
    fun rotatedImmediateSetsCarryFromBit31() {
        load(0xE3B004FF.toInt()) // MOVS R0,#&FF000000
        run(1)
        assertEquals(0xFF000000.toInt(), cpu.register(0))
        assertTrue(cpu.psr and Arm2.C_BIT != 0)
    }

    @Test
    fun r15ReadsEightAheadWithStatusAsRmButNotAsRn() {
        load(0xE1A0000F.toInt(), 0xE28F1000.toInt()) // MOV R0,PC; ADD R1,PC,#0
        run(2)
        assertEquals(0x8008 or Arm2.I_BIT or Arm2.F_BIT or Arm2.SVC, cpu.register(0))
        assertEquals(0x800C, cpu.register(1))
    }

    @Test
    fun registerShiftReadsR15TwelveAhead() {
        load(0xE1A0021F.toInt(), registers = mapOf(2 to 0)) // MOV R0,PC,LSL R2
        run(1)
        assertEquals(0x800C or Arm2.I_BIT or Arm2.F_BIT or Arm2.SVC, cpu.register(0))
    }

    @Test
    fun teqpChangesModeAndBanksRegisters() {
        // MOV R13,#1; TEQP PC,#0 (user mode, interrupts on); MOV R0,R13
        load(0xE3A0D001.toInt(), 0xE33FF000.toInt(), 0xE1A0000D.toInt())
        run(3)
        assertEquals(Arm2.USER, cpu.mode)
        assertEquals(0, cpu.register(0))
        assertEquals(1, cpu.bankedRegister(Arm2.SVC, 13))
        assertFalse(bus.privileged)
    }

    @Test
    fun userModeCannotChangeModeOrMasks() {
        load(0xE33FF003.toInt(), mode = Arm2.USER) // TEQP PC,#3
        cpu.loadState(List(15) { 0 }, 0x8000, Arm2.USER) // interrupts enabled
        run(1)
        assertEquals(Arm2.USER, cpu.mode)
        assertEquals(0, cpu.psr)
    }

    @Test
    fun fiqModeHasItsOwnR8ToR14() {
        // MOV R8,#8 (SVC); TEQP PC,#&0C000001 (FIQ); MOV R8,#9; TEQP PC,#&0C000003 (SVC); MOV R0,R8
        load(0xE3A08008.toInt(), 0xE33FF000.toInt() or encodeImmediate(0x0C000001), 0xE3A08009.toInt(),
            0xE33FF000.toInt() or encodeImmediate(0x0C000003), 0xE1A00008.toInt())
        run(5)
        assertEquals(Arm2.SVC, cpu.mode)
        assertEquals(8, cpu.register(0))
        assertEquals(9, cpu.bankedRegister(Arm2.FIQ, 8))
    }

    @Test
    fun loadsAndStores() {
        bus.poke(0x100, 0x44332211)
        // LDR R0,[R1]; LDR R2,[R1,#1] (rotated); LDRB R3,[R1,#2]; STRB R3,[R1,#4]!; LDR R4,[R1],#4
        load(0xE5910000.toInt(), 0xE5912001.toInt(), 0xE5D13002.toInt(), 0xE5E13004.toInt(), 0xE4914004.toInt(),
            registers = mapOf(1 to 0x100))
        run(5)
        assertEquals(0x44332211, cpu.register(0))
        assertEquals(0x11443322, cpu.register(2))
        assertEquals(0x33, cpu.register(3))
        assertEquals(0x33, bus.readByte(0x104))
        assertEquals(0x00000033, cpu.register(4))
        assertEquals(0x108, cpu.register(1))
    }

    @Test
    fun storingR15StoresTwelveAheadWithStatus() {
        load(0xE581F000.toInt(), registers = mapOf(1 to 0x200)) // STR PC,[R1]
        run(1)
        assertEquals(0x800C or Arm2.I_BIT or Arm2.F_BIT or Arm2.SVC, bus.readWord(0x200))
    }

    @Test
    fun loadingR15KeepsTheStatus() {
        bus.poke(0x200, 0xF0009000.toInt())
        load(0xE591F000.toInt(), registers = mapOf(1 to 0x200)) // LDR PC,[R1]
        run(1)
        assertEquals(0x9000, cpu.pc)
        assertEquals(Arm2.I_BIT or Arm2.F_BIT or Arm2.SVC, cpu.psr)
    }

    @Test
    fun stackPushAndPopWithStatusRestore() {
        // STMFD R13!,{R0-R3,R14}; LDMFD R13!,{R0-R3,PC}^
        load(0xE92D400F.toInt(), 0xE8FD800F.toInt(), registers = mapOf(0 to 10, 1 to 11, 2 to 12, 3 to 13, 13 to 0x1000, 14 to (0x9000 or Arm2.C_BIT)))
        run(1)
        assertEquals(0x1000 - 20, cpu.register(13))
        assertEquals(listOf(10, 11, 12, 13), (0..3).map { bus.readWord(0x1000 - 20 + 4 * it) })
        run(1)
        // The status came back as user mode, so the written-back R13 is SVC's.
        assertEquals(0x1000, cpu.bankedRegister(Arm2.SVC, 13))
        assertEquals(0x9000, cpu.pc)
        assertEquals(Arm2.C_BIT, cpu.psr) // user mode, interrupts on: as loaded
    }

    @Test
    fun stmWithHatStoresUserRegisters() {
        // MOV R13,#&55 in SVC, then STMIA R0,{R13}^
        load(0xE3A0D055.toInt(), 0xE8C02000.toInt(), registers = mapOf(0 to 0x300))
        run(2)
        assertEquals(0, bus.readWord(0x300)) // user R13, not SVC's
    }

    @Test
    fun stmStoresTheOldBaseWhenItIsFirst() {
        load(0xE8A00003.toInt(), registers = mapOf(0 to 0x300, 1 to 7)) // STMIA R0!,{R0,R1}
        run(1)
        assertEquals(0x300, bus.readWord(0x300))
        assertEquals(0x308, cpu.register(0))
    }

    @Test
    fun branchWithLink() {
        load(0xEB000002.toInt()) // BL &8010
        run(1)
        assertEquals(0x8010, cpu.pc)
        assertEquals(0x8004 or Arm2.I_BIT or Arm2.F_BIT or Arm2.SVC, cpu.register(14))
    }

    @Test
    fun swiEntersSupervisorModeAndMovsReturns() {
        bus.poke(0x08, 0xE1B0F00E.toInt()) // MOVS PC,R14
        load(0xEF000011.toInt(), mode = Arm2.USER, status = Arm2.Z_BIT)
        cpu.loadState(List(15) { 0 }, 0x8000, Arm2.USER or Arm2.Z_BIT)
        cpu.step()
        assertEquals(ArmStep.SWI, cpu.lastStep)
        assertEquals(0x08, cpu.pc)
        assertEquals(Arm2.SVC, cpu.mode)
        assertEquals(0x8004 or Arm2.Z_BIT, cpu.register(14))
        assertTrue(bus.privileged)
        cpu.step()
        assertEquals(0x8004, cpu.pc)
        assertEquals(Arm2.USER or Arm2.Z_BIT, cpu.psr)
        assertFalse(bus.privileged)
    }

    @Test
    fun irqIsTakenWhenEnabledAndReturnsWithSubs() {
        bus.poke(0x18, 0xE25EF004.toInt()) // SUBS PC,R14,#4
        load(0xE1A00000.toInt(), 0xE1A00000.toInt()) // NOPs
        cpu.loadState(List(15) { 0 }, 0x8000, Arm2.SVC)
        cpu.irqLine = true
        cpu.step()
        assertEquals(ArmStep.IRQ, cpu.lastStep)
        assertEquals(0x18, cpu.pc)
        assertEquals(Arm2.IRQ or Arm2.I_BIT, cpu.psr)
        cpu.irqLine = false
        cpu.step()
        assertEquals(0x8000, cpu.pc)
        assertEquals(Arm2.SVC, cpu.psr)
    }

    @Test
    fun maskedInterruptsWait() {
        load(0xE1A00000.toInt())
        cpu.irqLine = true
        cpu.fiqLine = true
        cpu.step()
        assertEquals(ArmStep.INSTRUCTION, cpu.lastStep)
    }

    @Test
    fun fiqTakesPriorityAndMasksBoth() {
        load(0xE1A00000.toInt())
        cpu.loadState(List(15) { 0 }, 0x8000, Arm2.SVC)
        cpu.irqLine = true
        cpu.fiqLine = true
        cpu.step()
        assertEquals(ArmStep.FIQ, cpu.lastStep)
        assertEquals(0x1C, cpu.pc)
        assertEquals(Arm2.FIQ or Arm2.I_BIT or Arm2.F_BIT, cpu.psr)
    }

    @Test
    fun multiplyAndAccumulate() {
        // MUL R2,R0,R1; MLAS R3,R0,R1,R2
        load(0xE0020190.toInt(), 0xE0332190.toInt(), registers = mapOf(0 to 7, 1 to -3))
        run(2)
        assertEquals(-21, cpu.register(2))
        assertEquals(-42, cpu.register(3))
        assertTrue(cpu.psr and Arm2.N_BIT != 0)
    }

    @Test
    fun coprocessorInstructionsAreUndefined() {
        load(0xEE000010.toInt())
        cpu.step()
        assertEquals(ArmStep.UNDEFINED, cpu.lastStep)
        assertEquals(0x04, cpu.pc)
        assertEquals(0x8004 or Arm2.I_BIT or Arm2.F_BIT or Arm2.SVC, cpu.register(14))
    }

    @Test
    fun dataAbortReturnsEightOnAndWritesTheBaseBack() {
        val bus = TestBus(abortFrom = 0x8000)
        val cpu = Arm2(bus)
        bus.poke(0x100, 0xE5B10004.toInt()) // LDR R0,[R1,#4]!
        cpu.loadState(List(15) { if (it == 1) 0x9000 else 0 }, 0x100, Arm2.SVC)
        cpu.step()
        assertEquals(ArmStep.DATA_ABORT, cpu.lastStep)
        assertEquals(0x10, cpu.pc)
        assertEquals(0x108 or Arm2.SVC, cpu.register(14))
        assertEquals(0x9004, cpu.register(1))
        assertEquals(0, cpu.register(0))
    }

    @Test
    fun addressesBeyond26BitsRaiseAnAddressException() {
        load(0xE5910000.toInt(), registers = mapOf(1 to 0x04000000))
        cpu.step()
        assertEquals(ArmStep.ADDRESS_EXCEPTION, cpu.lastStep)
        assertEquals(0x14, cpu.pc)
    }

    @Test
    fun prefetchAbort() {
        val bus = TestBus(abortFrom = 0x8000)
        val cpu = Arm2(bus)
        cpu.loadState(List(15) { 0 }, 0x8000, Arm2.SVC)
        cpu.step()
        assertEquals(ArmStep.PREFETCH_ABORT, cpu.lastStep)
        assertEquals(0x0C, cpu.pc)
        assertEquals(0x8004 or Arm2.SVC, cpu.register(14))
    }

    @Test
    fun cycleCounts() {
        // MOV R0,#1 (1S); B to the next instruction (2S+1N); LDR R0,[R1] (1S+1N+1I)
        load(0xE3A00001.toInt(), 0xEAFFFFFF.toInt(), 0xE5910000.toInt())
        assertEquals(1, cpu.step())
        assertEquals(4, cpu.step())
        assertEquals(4, cpu.step())
    }

    private fun encodeImmediate(value: Int): Int {
        for (rotate in 0 until 16) {
            val byte = value.rotateLeft(rotate * 2)
            if (byte and 0xFF.inv() == 0) return (rotate shl 8) or byte
        }
        error("Not an ARM immediate: $value")
    }
}

class DisassemblerTest {
    private fun dis(word: Int, address: Int = 0x8000) = Disassembler.disassemble(word, address)

    @Test
    fun instructions() {
        assertEquals("MOV R0,#&1", dis(0xE3A00001.toInt()))
        assertEquals("ADDS R2,R0,R1", dis(0xE0902001.toInt()))
        assertEquals("MOVNE R1,R0,LSL #4", dis(0x11A01200))
        assertEquals("TEQP PC,#&0", dis(0xE33FF000.toInt()))
        assertEquals("MOVS PC,R14", dis(0xE1B0F00E.toInt()))
        assertEquals("LDR R0,[R1,#&4]!", dis(0xE5B10004.toInt()))
        assertEquals("LDRB R3,[R1,#&2]", dis(0xE5D13002.toInt()))
        assertEquals("STMFD R13!,{R0-R3,R14}", dis(0xE92D400F.toInt()))
        assertEquals("LDMFD R13!,{R0-R3,PC}^", dis(0xE8FD800F.toInt()))
        assertEquals("BL &8010", dis(0xEB000002.toInt()))
        assertEquals("B &8000", dis(0xEAFFFFFE.toInt()))
        assertEquals("SWI &11", dis(0xEF000011.toInt()))
        assertEquals("MLAS R3,R0,R1,R2", dis(0xE0332190.toInt()))
        assertEquals("LDR R0,&8010", dis(0xE59F0008.toInt()))
    }
}
