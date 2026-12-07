// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-FileCopyrightText: 2026 The Beebslop contributors
// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.debugger

import arcslop.cpu.ArmState
import arcslop.cpu.ArmStep

/**
 * The machine as the debugger window shows it, copied on the emulation thread
 * so the window can read it at leisure without touching the live machine.
 * [DebugSession] makes them.
 */
class DebugSnapshot(
    /** R0-R14 of the current mode, the PC and the status. */
    val state: ArmState,
    /** R8-R14 of each processor mode, by mode number (user, FIQ, IRQ, SVC): seven registers each. */
    val banks: List<List<Int>>,
    val lastStep: ArmStep,
    /** CPU clocks (8 MHz) since power on. */
    val cycles: Long,
    /** Video frames since power on, as the machine counts them. */
    val frame: Long,
    /** Reads the word at an address as the CPU saw memory when the snapshot was made, without side effects. */
    private val memory: (address: Int) -> Int,
    val breakpoints: List<Int>,
    val paused: Boolean,
    /** Why the machine is stopped, or null while it runs. */
    val stopReason: String?,
) {
    /** The word at [address], rounded down to a word. */
    fun peekWord(address: Int): Int = memory(address and 0x3FFFFFC)

    fun peekByte(address: Int): Int = (peekWord(address) ushr ((address and 3) * 8)) and 0xFF
}
