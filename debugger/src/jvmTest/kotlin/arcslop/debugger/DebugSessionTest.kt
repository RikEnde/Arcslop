// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-FileCopyrightText: 2026 The Beebslop contributors
// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.debugger

import arcslop.cpu.Arm2
import arcslop.cpu.ArmBus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The session driven by a minimal machine: an ARM2 on 64 KiB of RAM, one "frame" per 10 steps. */
class DebugSessionTest {
    private val memory = IntArray(0x4000)
    private val cpu = Arm2(object : ArmBus {
        override fun readWord(address: Int) = memory[(address and 0xFFFF) ushr 2]
        override fun readByte(address: Int) = (readWord(address) ushr ((address and 3) * 8)) and 0xFF
        override fun writeWord(address: Int, value: Int) { memory[(address and 0xFFFF) ushr 2] = value }
        override fun writeByte(address: Int, value: Int) {}
        override var privileged = true
    })
    private val session = DebugSession({ memory[(it and 0xFFFF) ushr 2] }, { val copy = memory.copyOf(); { copy[(it and 0xFFFF) ushr 2] } }, framesPerSnapshot = 2)
    private val queue = ArrayDeque<() -> Unit>()
    private var paused = false
    private var wasPaused = false
    private var frame = 0L
    private val target = session.target(post = { queue += it }, cpu = { cpu }, setPaused = { paused = it })
    private val snapshots = mutableListOf<DebugSnapshot>()

    init {
        // &8000: ADD R1,R1,#1 / BL &9000 / B &8000;  &9000: ADD R2,R2,#1 / MOV PC,R14
        listOf(0xE2811001, 0xEB0003FD, 0xEAFFFFFC).forEachIndexed { i, w -> memory[(0x8000 shr 2) + i] = w.toInt() }
        listOf(0xE2822001, 0xE1A0F00E).forEachIndexed { i, w -> memory[(0x9000 shr 2) + i] = w.toInt() }
        cpu.loadState(List(15) { 0 }, 0x8000, Arm2.SVC or Arm2.I_BIT or Arm2.F_BIT)
    }

    /** One pass of a machine loop, as in DebugSession's documentation. */
    private fun loop(passes: Int = 1) = repeat(passes) {
        while (queue.isNotEmpty()) queue.removeFirst()()
        if (paused != wasPaused) {
            wasPaused = paused
            session.pausedChanged(paused)
        }
        session.tick(cpu, paused, frame)
        if (!paused) {
            for (n in 0 until 10) {
                if (session.shouldStop(cpu)) {
                    paused = true
                    return@repeat
                }
                cpu.step()
                session.stepped(cpu)
            }
            frame++
        }
    }

    @Test
    fun snapshotsOnlyWhileWatched() {
        loop(4)
        assertTrue(snapshots.isEmpty())
        target.watch { snapshots += it }
        loop()
        assertEquals(1, snapshots.size, "one straight away")
        loop(4)
        assertEquals(3, snapshots.size, "then every other frame while running")
        target.watch(null)
        loop(4)
        assertEquals(3, snapshots.size)
    }

    @Test
    fun breakpointStopsAndSaysWhy() {
        target.watch { snapshots += it }
        target.setBreakpoint(0x9000, true)
        loop(3)
        assertTrue(paused)
        val last = snapshots.last()
        assertTrue(last.paused)
        assertEquals("Breakpoint at &9000", last.stopReason)
        assertEquals(0x9000, last.state.pc)
        assertEquals(listOf(0x9000), last.breakpoints)
        assertEquals(0xE2822001.toInt(), last.peekWord(0x9000))
        assertEquals(0x82, last.peekByte(0x9002))
        assertEquals(0x8008, last.banks[Arm2.SVC][6] and Arm2.PC_MASK) // R14_svc: the return address
    }

    @Test
    fun snapshotsKeepTheMemoryTheyWereMadeWith() {
        target.watch { snapshots += it }
        target.debugPause()
        loop(2)
        memory[0x9000 shr 2] = 0
        assertEquals(0xE2822001.toInt(), snapshots.last().peekWord(0x9000))
    }

    @Test
    fun stepsAndContinues() {
        target.watch { snapshots += it }
        target.setBreakpoint(0x9000, true)
        loop(3)
        target.debugStepOut()
        loop(3)
        assertEquals(0x8008, cpu.pc)
        assertEquals("Stepped", snapshots.last().stopReason)
        target.debugStepInto()
        loop(3)
        assertEquals(0x8000, cpu.pc)
        target.debugStepOver()
        loop(3)
        target.setBreakpoint(0x9000, false)
        target.debugStepOver() // BL &9000, run whole
        loop(3)
        assertEquals(0x8008, cpu.pc)
        assertEquals(2, cpu.register(2)) // Once in the step out, once now
        target.setBreakpoint(0x9000, true)
        target.debugContinue()
        loop(3)
        assertEquals("Breakpoint at &9000", snapshots.last().stopReason)
        target.debugRunTo(0x8008)
        loop(3)
        assertEquals("Ran to &8008", snapshots.last().stopReason)
    }

    @Test
    fun pauseAndResumeClearTheReason() {
        target.watch { snapshots += it }
        target.debugPause()
        loop(2)
        assertEquals("Paused", snapshots.last().stopReason)
        session.stopped("Something else")
        loop()
        assertEquals("Something else", snapshots.last().stopReason)
        target.debugContinue()
        loop()
        assertFalse(snapshots.last().paused)
        assertNull(snapshots.last().stopReason)
    }

    @Test
    fun breakpointChangesSendASnapshotWhilePaused() {
        target.watch { snapshots += it }
        target.debugPause()
        loop(3)
        val before = snapshots.size
        target.toggleBreakpoint(0x8008)
        loop()
        assertEquals(before + 1, snapshots.size)
        assertEquals(listOf(0x8008), snapshots.last().breakpoints)
        target.clearBreakpoints()
        loop()
        assertEquals(emptyList(), snapshots.last().breakpoints)
    }
}
