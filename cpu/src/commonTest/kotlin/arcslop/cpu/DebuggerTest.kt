// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.cpu

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DebuggerTest {
    private val bus = TestBus()
    private val cpu = Arm2(bus)
    private val debugger = Debugger { bus.readWord(it) }

    /**
     * ```
     * &0008  B &B000              ; SWI vector
     * &0018  B &A000              ; IRQ vector
     * &8000  BL &9000
     * &8004  MOV R0,#1
     * &8008  B &8008
     * &8100  SWI &10
     * &8104  MOV R0,#1
     * &8200  MOV R14,PC           ; a call the RISC OS way
     * &8204  MOV PC,R5            ; R5 = &9100
     * &8208  MOV R0,#2
     * &9000  STMFD R13!,{R14}
     * &9004  ADD R1,R1,#1
     * &9008  BL &9100
     * &900C  LDMFD R13!,{PC}
     * &9100  ADD R2,R2,#1
     * &9104  MOV PC,R14
     * &A000  ADD R3,R3,#1         ; IRQ handler
     * &A004  SUBS PC,R14,#4
     * &B000  ADD R4,R4,#1         ; SWI handler
     * &B004  MOVS PC,R14
     * ```
     * It starts in user mode with interrupts enabled and R13 = &F000.
     */
    private fun load(pc: Int = 0x8000) {
        bus.poke(0x0008, 0xEA002BFC.toInt())
        bus.poke(0x0018, 0xEA0027F8.toInt())
        bus.poke(0x8000, 0xEB0003FE.toInt(), 0xE3A00001.toInt(), 0xEAFFFFFE.toInt())
        bus.poke(0x8100, 0xEF000010.toInt(), 0xE3A00001.toInt())
        bus.poke(0x8200, 0xE1A0E00F.toInt(), 0xE1A0F005.toInt(), 0xE3A00002.toInt())
        bus.poke(0x9000, 0xE92D4000.toInt(), 0xE2811001.toInt(), 0xEB00003C.toInt(), 0xE8BD8000.toInt())
        bus.poke(0x9100, 0xE2822001.toInt(), 0xE1A0F00E.toInt())
        bus.poke(0xA000, 0xE2833001.toInt(), 0xE25EF004.toInt())
        bus.poke(0xB000, 0xE2844001.toInt(), 0xE1B0F00E.toInt())
        val registers = List(15) { if (it == 13) 0xF000 else if (it == 5) 0x9100 else 0 }
        cpu.loadState(registers, pc, Arm2.USER)
    }

    /** Runs as the machine would, up to [limit] steps; returns the PC it stopped at, or -1. */
    private fun run(limit: Int = 1000, beforeStep: (Int) -> Unit = {}): Int {
        repeat(limit) { n ->
            if (debugger.active && debugger.shouldStop(cpu)) return cpu.pc
            beforeStep(n)
            cpu.step()
            if (debugger.active) debugger.stepped(cpu)
        }
        return -1
    }

    private fun r(index: Int) = cpu.register(index)

    @Test
    fun stopsBeforeABreakpoint() {
        load()
        debugger.setBreakpoint(0x9100)
        assertEquals(0x9100, run())
        assertEquals(Debugger.StopReason.BREAKPOINT, debugger.stopReason)
        assertEquals(0, r(2)) // ADD R2 hasn't run.
    }

    @Test
    fun continuingPassesTheBreakpointItStoppedAt() {
        load()
        debugger.setBreakpoint(0x8008) // The B loops to itself.
        assertEquals(0x8008, run())
        debugger.resume()
        assertEquals(0x8008, run()) // Once round the loop, then stops again.
        assertEquals(Debugger.StopReason.BREAKPOINT, debugger.stopReason)
    }

    @Test
    fun noBreakpointsMeansNothingToCheck() {
        assertFalse(debugger.active)
        debugger.toggleBreakpoint(0x3800000)
        assertTrue(debugger.active)
        assertEquals(listOf(0x3800000), debugger.breakpoints)
        debugger.toggleBreakpoint(0x3800000)
        assertFalse(debugger.active)
        debugger.setBreakpoint(0x8001) // Word aligned: the same as &8000.
        assertTrue(debugger.isBreakpoint(0x8000))
        debugger.clearBreakpoints()
        assertFalse(debugger.active)
    }

    @Test
    fun stepIntoFollowsTheCall() {
        load()
        debugger.stepInto()
        assertEquals(0x9000, run())
        assertEquals(Debugger.StopReason.STEP, debugger.stopReason)
        debugger.stepInto()
        assertEquals(0x9004, run())
        assertFalse(debugger.active) // Back to running, nothing to check.
    }

    @Test
    fun stepOverRunsTheWholeCall() {
        load()
        debugger.stepOver(cpu)
        assertEquals(0x8004, run())
        assertEquals(1, r(1))
        assertEquals(1, r(2))
        assertEquals(0xF000, r(13))
        debugger.stepOver(cpu) // Not a call: one instruction.
        assertEquals(0x8008, run())
    }

    @Test
    fun stepOverStillStopsAtABreakpointInsideTheCall() {
        load()
        debugger.setBreakpoint(0x9100)
        debugger.stepOver(cpu)
        assertEquals(0x9100, run())
        assertEquals(Debugger.StopReason.BREAKPOINT, debugger.stopReason)
    }

    @Test
    fun stepOverRunsASwi() {
        load(pc = 0x8100)
        debugger.stepOver(cpu)
        assertEquals(0x8104, run())
        assertEquals(1, r(4))
        assertEquals(Arm2.USER, cpu.mode)
    }

    @Test
    fun stepIntoASwiStopsInItsHandler() {
        load(pc = 0x8100)
        debugger.stepInto()
        assertEquals(0x0008, run())
        assertEquals(Arm2.SVC, cpu.mode)
        assertEquals(ArmStep.SWI, cpu.lastStep)
    }

    @Test
    fun stepOverRunsACallMadeTheRiscOsWay() {
        load(pc = 0x8200)
        debugger.stepInto()
        assertEquals(0x8204, run())
        debugger.stepOver(cpu)
        assertEquals(0x8208, run())
        assertEquals(1, r(2))
    }

    @Test
    fun stepOverSkipsAnInterrupt() {
        load(pc = 0x8004)
        debugger.stepOver(cpu)
        // The IRQ arrives before MOV R0,#1, and is serviced first.
        assertEquals(0x8008, run { n -> cpu.irqLine = n == 0 })
        assertEquals(1, r(3))
        assertEquals(1, r(0))
        assertEquals(Arm2.USER, cpu.mode)
    }

    @Test
    fun stepIntoStopsInAnInterruptHandler() {
        load()
        cpu.irqLine = true
        debugger.stepInto()
        assertEquals(0x0018, run())
        assertEquals(ArmStep.IRQ, cpu.lastStep)
        assertEquals(Arm2.IRQ, cpu.mode)
    }

    @Test
    fun stepOutReturnsToTheCaller() {
        load()
        debugger.setBreakpoint(0x9100)
        run()
        debugger.setBreakpoint(0x9100, on = false)
        debugger.stepOut()
        assertEquals(0x900C, run())
        debugger.stepOut()
        assertEquals(0x8004, run())
    }

    @Test
    fun stepOutRunsCallsOnTheWay() {
        load()
        debugger.stepInto()
        run()
        debugger.stepInto()
        assertEquals(0x9004, run())
        debugger.stepOut() // Over BL &9100 and its MOV PC,R14, out at LDMFD.
        assertEquals(0x8004, run())
        assertEquals(1, r(2))
    }

    @Test
    fun stepOutLeavesAnInterruptHandler() {
        load()
        cpu.irqLine = true
        debugger.stepInto()
        run()
        cpu.irqLine = false
        debugger.stepOut()
        assertEquals(0x8000, run()) // Back where it was interrupted.
        assertEquals(1, r(3))
        assertEquals(Arm2.USER, cpu.mode)
    }

    @Test
    fun runToStopsAtTheAddress() {
        load()
        debugger.runTo(0x9104)
        assertEquals(0x9104, run())
        assertEquals(Debugger.StopReason.RUN_TO, debugger.stopReason)
        assertEquals(1, r(2))
    }

    @Test
    fun recognisesCallsAndReturns() {
        assertTrue(Debugger.isReturn(0xE1A0F00E.toInt())) // MOV PC,R14
        assertTrue(Debugger.isReturn(0xE1B0F00E.toInt())) // MOVS PC,R14
        assertTrue(Debugger.isReturn(0xE25EF004.toInt())) // SUBS PC,R14,#4
        assertTrue(Debugger.isReturn(0xE8BD8000.toInt())) // LDMFD R13!,{PC}
        assertTrue(Debugger.isReturn(0xE49DF004.toInt())) // LDR PC,[R13],#4
        assertFalse(Debugger.isReturn(0xE1A0F005.toInt())) // MOV PC,R5
        assertFalse(Debugger.isReturn(0xE08FF100.toInt())) // ADD PC,PC,R0,LSL #2
        assertFalse(Debugger.isReturn(0xE1A0E00F.toInt())) // MOV R14,PC
        assertTrue(Debugger.isCallMark(0xE1A0E00F.toInt()))
        assertTrue(Debugger.isCallMark(0xE28FE004.toInt())) // ADD R14,PC,#4
        assertFalse(Debugger.isCallMark(0xE1A0E000.toInt())) // MOV R14,R0
    }

    @Test
    fun conditionsFollowTheFlags() {
        assertTrue(Debugger.conditionPasses(0x0, Arm2.Z_BIT)) // EQ
        assertFalse(Debugger.conditionPasses(0x0, 0))
        assertTrue(Debugger.conditionPasses(0x8, Arm2.C_BIT)) // HI
        assertFalse(Debugger.conditionPasses(0x8, Arm2.C_BIT or Arm2.Z_BIT))
        assertTrue(Debugger.conditionPasses(0xB, Arm2.N_BIT)) // LT
        assertTrue(Debugger.conditionPasses(0xE, 0)) // AL
        assertFalse(Debugger.conditionPasses(0xF, 0)) // NV
    }
}
