// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.archimedes

import arcslop.cpu.ArmStep
import arcslop.cpu.Disassembler
import kotlin.test.Test

/** Not a check: prints how far RISC OS gets, for working on the boot. Run with -Dprobe=true. */
class BootProbeTest {
    @Test
    fun probe() {
        if (System.getProperty("probe") != "true" && System.getenv("PROBE") != "true") return
        val machine = freshMachine()
        val history = IntArray(64)
        var h = 0
        val counts = mutableMapOf<ArmStep, Int>()
        val seconds = (System.getenv("PROBE_SECONDS") ?: "10").toDouble()
        val end = (seconds * ArcClock.TICKS_PER_SECOND).toLong()
        var nextReport = 0L
        var released = false
        while (machine.clock.ticks < end) {
            history[h++ and 63] = machine.cpu.pc
            machine.step()
            val kind = machine.cpu.lastStep
            if (kind != ArmStep.INSTRUCTION) counts.merge(kind, 1, Int::plus)
            if (!released && machine.clock.ticks > 2 * ArcClock.TICKS_PER_SECOND) {
                machine.keyboard.release(ArcKey.DELETE)
                machine.keyboardChanged()
                released = true
            }
            if (machine.clock.ticks >= nextReport) {
                println(
                    "t=%.2fs PC=%08X %s frames=%d %dx%d romAt0=%s exceptions=%s".format(
                        machine.clock.ticks / 24e6, machine.cpu.pc, machine.cpu.state().flags, machine.vidc.frames,
                        machine.vidc.frameWidth, machine.vidc.frameHeight, machine.memc.romAtZero, counts,
                    ),
                )
                nextReport += ArcClock.TICKS_PER_SECOND / 2
            }
        }
        println(machine.cpu.state().summary)
        val dis = Disassembler({ machine.memc.peekWord(it) })
        println("Last PCs:")
        for (i in 0 until 64) {
            val pc = history[(h + i) and 63]
            if (i >= 48) println("%08X  %s".format(pc, dis.disassemble(machine.memc.peekWord(pc), pc)))
        }
        println("Saved " + machine.savePicture("probe").absolutePath)
    }
}
