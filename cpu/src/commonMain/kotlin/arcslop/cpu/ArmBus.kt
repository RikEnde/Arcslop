// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.cpu

/**
 * The ARM2's view of the machine: a 26-bit address bus and a 32-bit data bus.
 *
 * Addresses passed in are already within 26 bits. Word accesses pass the
 * address with its two low bits intact; the memory system ignores them, and
 * the CPU rotates an unaligned word load itself. A byte store passes the byte;
 * on the real data bus it appears on all four byte lanes.
 *
 * A memory controller that refuses an access (MEMC on a page fault or a
 * privilege violation) says so through [abort]: the CPU asks right after each
 * access whose abort matters, and the call clears the flag.
 *
 * The CPU keeps [privileged] up to date: true in FIQ, IRQ and SVC mode, false
 * in user mode and for LDRT/STRT. It is MEMC's SPVMD input.
 *
 * Implementations must not call back into the CPU.
 */
interface ArmBus {
    fun readWord(address: Int): Int
    fun readByte(address: Int): Int
    fun writeWord(address: Int, value: Int)
    fun writeByte(address: Int, value: Int)

    /** An opcode fetch; by default an ordinary word read. */
    fun fetch(address: Int): Int = readWord(address)

    /** True if the access just made was aborted; reading it clears it. */
    fun abort(): Boolean = false

    var privileged: Boolean
}
