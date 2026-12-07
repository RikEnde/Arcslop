// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-FileCopyrightText: 2026 The Beebslop contributors
// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.cpu

/**
 * Breakpoints and stepping for an [Arm2], independent of any machine.
 *
 * The debugger never runs the CPU. The machine's own loop asks it before
 * every step, and tells it after:
 *
 * ```
 * while (...) {
 *     if (debugger.active && debugger.shouldStop(cpu)) { pause; break }
 *     machine.step()
 *     if (debugger.active) debugger.stepped(cpu)
 * }
 * ```
 *
 * That leaves timing, interrupt lines and the rest of the machine to the
 * machine. It reads memory through [peek], a word at a time, which must not
 * have side effects, and only to see which instruction is next. "Stopped at X"
 * means the CPU is about to execute X: a breakpoint stops before its
 * instruction runs.
 *
 * The ARM has no call or return instructions as such, so stepping goes by the
 * usual idioms:
 * - A call is `BL`, a `SWI`, or a jump that writes the PC straight after
 *   `MOV R14,PC` (or `ADD R14,PC,#n`), as RISC OS calls vectors. Step over
 *   runs it until the PC comes back to the next instruction in the same
 *   processor mode, with R13 no lower than it was, so recursion doesn't stop
 *   early.
 * - A return is an instruction that writes the PC from R14 (`MOV PC,R14`,
 *   `MOVS PC,R14`, `SUBS PC,R14,#4`), an `LDM` that loads the PC, or an `LDR`
 *   of the PC from the stack (`LDR PC,[R13],#4`). Step out runs until a return
 *   that isn't matched by a call or exception entered on the way.
 *
 * Interrupts taken during a step over run to their return without stopping.
 * Code that returns some other way, such as through a jump table, can make
 * step out run on to the next breakpoint.
 *
 * Commands such as [stepOver] take effect when the machine runs again. After
 * any stop, or any command, the instruction at the PC runs before breakpoints
 * are checked again, so continuing from a breakpoint doesn't stop on it at once.
 *
 * Not thread safe: use it from the thread that runs the CPU.
 */
class Debugger(private val peek: (address: Int) -> Int) {
    enum class StopReason {
        /** The PC reached a breakpoint. */
        BREAKPOINT,

        /** A step into, over or out finished. */
        STEP,

        /** The PC reached the address of [runTo]. */
        RUN_TO,
    }

    private enum class Mode { RUN, STEP_INTO, STEP_OVER, STEP_OUT, RETURN_TO, RUN_TO }

    private val breaks = HashSet<Int>()
    private var mode = Mode.RUN

    /** False for the first check after a stop or a command, so the PC's own breakpoint is passed. */
    private var armed = true

    /** The step has done what it was asked to: stop at the next check. */
    private var completed = false

    /** Where [Mode.RETURN_TO] and [Mode.RUN_TO] stop; for RETURN_TO, also in [targetMode] with R13 at least [stackLevel]. */
    private var target = 0
    private var targetMode = 0
    private var stackLevel = 0

    /** For RETURN_TO back from an interrupt: on arriving, step over the interrupted instruction rather than stop. */
    private var thenStepOver = false

    /** Calls and exceptions entered and not yet returned from, during a step out. */
    private var depth = 0

    // The instruction about to run, noted by shouldStop for stepped.
    private var pcBefore = 0
    private var modeBefore = 0
    private var psrBefore = 0
    private var instructionBefore = 0
    private var callMarkBefore = false

    /** Why the last stop happened. */
    var stopReason: StopReason? = null
        private set

    /** False when there is nothing to check, so the machine can skip the calls. */
    val active: Boolean get() = mode != Mode.RUN || breaks.isNotEmpty()

    /** The breakpoint addresses, lowest first. */
    val breakpoints: List<Int> get() = breaks.sortedBy { it.toUInt() }

    fun isBreakpoint(address: Int): Boolean = (address and Arm2.PC_MASK) in breaks

    fun setBreakpoint(address: Int, on: Boolean = true) {
        val a = address and Arm2.PC_MASK
        if (on) breaks += a else breaks -= a
    }

    /** Sets a breakpoint at [address] or removes the one there; returns whether there is one now. */
    fun toggleBreakpoint(address: Int): Boolean {
        val on = !isBreakpoint(address)
        setBreakpoint(address, on)
        return on
    }

    fun clearBreakpoints() = breaks.clear()

    /** Run until a breakpoint. */
    fun resume() = start(Mode.RUN)

    /** Execute one instruction, or take one exception and stop at the first instruction of its handler. */
    fun stepInto() = start(Mode.STEP_INTO)

    /**
     * Execute one instruction, treating a call (see the class notes) as one
     * instruction. An interrupt taken on the way runs to its return without
     * stopping.
     */
    fun stepOver(cpu: Arm2) {
        val pc = cpu.pc
        if (isCall(peek(pc), peek((pc - 4) and Arm2.PC_MASK))) {
            returnTo((pc + 4) and Arm2.PC_MASK, cpu.mode, cpu.register(13))
        } else {
            start(Mode.STEP_OVER)
        }
    }

    /** Run until the current routine or exception handler returns: see the class notes for what counts. */
    fun stepOut() {
        start(Mode.STEP_OUT)
    }

    /** Run until the PC reaches [address], or a breakpoint. */
    fun runTo(address: Int) {
        start(Mode.RUN_TO)
        target = address and Arm2.PC_MASK
    }

    private fun start(newMode: Mode) {
        mode = newMode
        armed = false
        completed = false
        depth = 0
        thenStepOver = false
    }

    private fun returnTo(address: Int, inMode: Int, r13: Int) {
        start(Mode.RETURN_TO)
        target = address
        targetMode = inMode
        stackLevel = r13
    }

    /**
     * Call before each step. True means stop: don't step, and see [stopReason].
     * False means go ahead and step, then call [stepped].
     */
    fun shouldStop(cpu: Arm2): Boolean {
        val pc = cpu.pc
        val reason = when {
            armed && pc in breaks -> StopReason.BREAKPOINT
            completed -> StopReason.STEP
            !armed -> null
            mode == Mode.RETURN_TO && pc == target && cpu.mode == targetMode &&
                cpu.register(13).toUInt() >= stackLevel.toUInt() -> {
                if (thenStepOver) {
                    // Back from the interrupt: now the instruction it held up.
                    start(Mode.STEP_OVER)
                    armed = true
                    null
                } else {
                    StopReason.STEP
                }
            }
            mode == Mode.RUN_TO && pc == target -> StopReason.RUN_TO
            else -> null
        }
        if (reason != null) {
            stopReason = reason
            mode = Mode.RUN
            completed = false
            armed = false
            return true
        }
        armed = true
        if (mode == Mode.STEP_OVER || mode == Mode.STEP_OUT) {
            pcBefore = pc
            modeBefore = cpu.mode
            psrBefore = cpu.psr
            instructionBefore = peek(pc)
            callMarkBefore = isCallMark(peek((pc - 4) and Arm2.PC_MASK))
        }
        return false
    }

    /** Call after each step that [shouldStop] allowed. */
    fun stepped(cpu: Arm2) {
        val kind = cpu.lastStep
        when (mode) {
            Mode.RUN, Mode.RETURN_TO, Mode.RUN_TO -> {}
            Mode.STEP_INTO -> completed = true
            Mode.STEP_OVER -> when (kind) {
                // The interrupt came first: run it, then come back for the instruction.
                ArmStep.IRQ, ArmStep.FIQ -> {
                    returnTo(pcBefore, modeBefore, stackLevelOf(cpu, modeBefore))
                    armed = true
                    thenStepOver = true
                }
                // Floating point is emulated this way: treat it as one instruction.
                ArmStep.UNDEFINED -> {
                    returnTo((pcBefore + 4) and Arm2.PC_MASK, modeBefore, stackLevelOf(cpu, modeBefore))
                    armed = true
                }
                else -> completed = true
            }
            Mode.STEP_OUT -> when (kind) {
                ArmStep.INSTRUCTION -> {
                    if (!conditionPasses(instructionBefore ushr 28, psrBefore)) return
                    when {
                        isReturn(instructionBefore) -> if (depth == 0) completed = true else depth--
                        isBranchWithLink(instructionBefore) -> depth++
                        callMarkBefore && writesPc(instructionBefore) -> depth++
                    }
                }
                ArmStep.RESET -> completed = true
                // Every exception returns by one of the idioms.
                else -> depth++
            }
        }
    }

    /** R13 of [mode] now: the banked copy, if the CPU has since changed mode. */
    private fun stackLevelOf(cpu: Arm2, mode: Int): Int = cpu.bankedRegister(mode, 13)

    companion object {
        /** Whether condition field [condition] passes with the flags in [psr]. */
        fun conditionPasses(condition: Int, psr: Int): Boolean {
            val n = psr and Arm2.N_BIT != 0
            val z = psr and Arm2.Z_BIT != 0
            val c = psr and Arm2.C_BIT != 0
            val v = psr and Arm2.V_BIT != 0
            return when (condition and 0xF) {
                0x0 -> z
                0x1 -> !z
                0x2 -> c
                0x3 -> !c
                0x4 -> n
                0x5 -> !n
                0x6 -> v
                0x7 -> !v
                0x8 -> c && !z
                0x9 -> !c || z
                0xA -> n == v
                0xB -> n != v
                0xC -> !z && n == v
                0xD -> z || n != v
                0xE -> true
                else -> false
            }
        }

        fun isBranchWithLink(instruction: Int): Boolean = instruction and 0x0F000000 == 0x0B000000

        fun isSwi(instruction: Int): Boolean = instruction and 0x0F000000 == 0x0F000000

        /** `MOV R14,PC` or `ADD R14,PC,#n`: a return address set up for the jump after it. */
        fun isCallMark(instruction: Int): Boolean {
            if (!isDataProcessing(instruction)) return false
            val opcode = (instruction ushr 21) and 0xF
            val rd = (instruction ushr 12) and 0xF
            val rn = (instruction ushr 16) and 0xF
            val rm = instruction and 0xF
            val registerOperand = instruction and (1 shl 25) == 0
            return rd == 14 && when (opcode) {
                MOV -> registerOperand && rm == 15
                ADD -> rn == 15
                else -> false
            }
        }

        /** A call, given the instruction [before] it: see [Debugger]. */
        fun isCall(instruction: Int, before: Int): Boolean =
            isBranchWithLink(instruction) || isSwi(instruction) || isCallMark(before) && writesPc(instruction)

        /** Whether [instruction] writes the PC other than by a branch. */
        fun writesPc(instruction: Int): Boolean = when {
            isDataProcessing(instruction) -> {
                val opcode = (instruction ushr 21) and 0xF
                opcode !in TST..CMN && (instruction ushr 12) and 0xF == 15
            }
            isSingleTransfer(instruction) -> instruction and LOAD != 0 && (instruction ushr 12) and 0xF == 15
            isBlockTransfer(instruction) -> instruction and LOAD != 0 && instruction and 0x8000 != 0
            else -> false
        }

        /** A return: see [Debugger]. */
        fun isReturn(instruction: Int): Boolean = when {
            isBlockTransfer(instruction) -> instruction and LOAD != 0 && instruction and 0x8000 != 0
            isSingleTransfer(instruction) -> instruction and LOAD != 0 && (instruction ushr 12) and 0xF == 15 &&
                (instruction ushr 16) and 0xF == 13
            isDataProcessing(instruction) -> writesPc(instruction) && (
                (instruction ushr 16) and 0xF == 14 && (instruction ushr 21) and 0xF != MOV &&
                    (instruction ushr 21) and 0xF != MVN ||
                    instruction and (1 shl 25) == 0 && instruction and 0xF == 14
                )
            else -> false
        }

        private fun isDataProcessing(instruction: Int): Boolean {
            val group = (instruction ushr 25) and 7
            return group == 1 || group == 0 && instruction and 0x90 != 0x90
        }

        private fun isSingleTransfer(instruction: Int): Boolean {
            val group = (instruction ushr 25) and 7
            return group == 2 || group == 3 && instruction and 0x10 == 0
        }

        private fun isBlockTransfer(instruction: Int): Boolean = (instruction ushr 25) and 7 == 4

        private const val ADD = 0x4
        private const val TST = 0x8
        private const val CMN = 0xB
        private const val MOV = 0xD
        private const val MVN = 0xF
        private const val LOAD = 1 shl 20
    }
}
