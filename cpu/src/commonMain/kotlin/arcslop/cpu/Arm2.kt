// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.cpu

/**
 * The ARM2: 26-bit addressing, with the processor status in R15 beside the PC.
 *
 * R15 holds the flags N Z C V in bits 31-28, the interrupt masks I and F in
 * bits 27-26, the PC in bits 25-2 and the mode in bits 1-0. User, FIQ, IRQ and
 * supervisor modes each have their own R13 and R14, and FIQ its own R8-R12.
 *
 * Instructions run one at a time. Reading R15 gives the address of the
 * instruction plus 8, as the three-stage pipeline makes it, or plus 12 where
 * the ARM2 reads it a cycle later: as an operand of a register-specified shift,
 * and when stored. The pipeline itself is not modelled: an instruction that
 * rewrites the one after it is seen at once.
 *
 * The ARM2 has the multiply instructions but no SWP, and on the Archimedes no
 * coprocessor: SWP and every coprocessor instruction take the undefined
 * instruction trap, where RISC OS emulates floating point.
 *
 * [step] returns the time taken in 8 MHz clocks, counting the cycle types of
 * the ARM2 datasheet: an S cycle 1, an N cycle 2 (MEMC's non-sequential
 * access), and an I cycle 1.
 *
 * Sources: the *Acorn RISC Machine (ARM) Family Data Manual* (VLSI, 1990), and
 * the *ARM Architecture Reference Manual* on 26-bit behaviour.
 */
class Arm2(private val bus: ArmBus) {
    /** The registers of the current mode; [r]`[15]` is unused, see [pc]. */
    private val r = IntArray(16)
    private val userBank = IntArray(7) // R8-R14 of user mode (R8-R12 shared with IRQ and SVC)
    private val fiqBank = IntArray(7) // R8-R14 of FIQ mode
    private val irqBank = IntArray(2) // R13-R14 of IRQ mode
    private val svcBank = IntArray(2) // R13-R14 of SVC mode

    /** The address of the next instruction to execute (bits 25-2). */
    var pc: Int = 0
        private set
    var mode: Int = SVC
        private set
    private var n = false
    private var z = false
    private var c = false
    private var v = false
    private var irqMask = true
    private var fiqMask = true

    /** The IRQ input, level-sensitive, driven by IOC. */
    var irqLine = false

    /** The FIQ input, level-sensitive, driven by IOC. */
    var fiqLine = false

    /** Clocks counted for the current step. */
    private var cycles = 0

    /** Clocks since power-on. */
    var totalCycles: Long = 0
        private set

    /** What the last [step] did. */
    var lastStep: ArmStep = ArmStep.INSTRUCTION
        private set

    // Results of the barrel shifter.
    private var shifterCarry = false

    init {
        reset()
    }

    /** The processor status bits as they sit in R15. */
    val psr: Int
        get() = (if (n) N_BIT else 0) or (if (z) Z_BIT else 0) or (if (c) C_BIT else 0) or
            (if (v) V_BIT else 0) or (if (irqMask) I_BIT else 0) or (if (fiqMask) F_BIT else 0) or mode

    /** R15 as a program would store it: the next instruction's address, plus 8, with the status. */
    val r15: Int get() = ((pc + 8) and PC_MASK) or psr

    /** Register [index] of the current mode; R15 reads as [r15]. */
    fun register(index: Int): Int = if (index == 15) r15 else r[index]

    /** Register [index] of [bankMode], whatever the current mode. */
    fun bankedRegister(bankMode: Int, index: Int): Int {
        require(index in 0..14)
        if (bankMode == mode || index < 8 || (index < 13 && bankMode != FIQ && mode != FIQ)) return r[index]
        return when {
            bankMode == FIQ -> fiqBank[index - 8]
            index < 13 -> userBank[index - 8] // current mode is FIQ
            bankMode == USER -> userBank[index - 8]
            bankMode == IRQ -> irqBank[index - 13]
            else -> svcBank[index - 13]
        }
    }

    fun state(): ArmState = ArmState(IntArray(15) { r[it] }.toList(), pc, psr)

    /** Load registers for tests and debuggers: [registers] are R0-R14 of the mode in [status]. */
    fun loadState(registers: List<Int>, programCounter: Int, status: Int) {
        require(registers.size == 15)
        setStatus(status, privileged = true)
        for (i in 0..14) r[i] = registers[i]
        pc = programCounter and PC_MASK
    }

    /** The reset sequence: supervisor mode, both interrupts disabled, from address 0. */
    fun reset() {
        val old = r15
        switchMode(SVC)
        r[14] = old
        irqMask = true
        fiqMask = true
        pc = 0
        bus.privileged = true
        totalCycles += 3
        lastStep = ArmStep.RESET
    }

    /** Run one instruction, or take one interrupt; return the clocks it took. */
    fun step(): Int {
        cycles = 0
        when {
            fiqLine && !fiqMask -> {
                exception(VECTOR_FIQ, FIQ, pc + 4, disableFiq = true)
                lastStep = ArmStep.FIQ
            }
            irqLine && !irqMask -> {
                exception(VECTOR_IRQ, IRQ, pc + 4, disableFiq = false)
                lastStep = ArmStep.IRQ
            }
            else -> {
                lastStep = ArmStep.INSTRUCTION
                val instruction = bus.fetch(pc)
                if (bus.abort()) {
                    exception(VECTOR_PREFETCH_ABORT, SVC, pc + 4, disableFiq = false)
                    lastStep = ArmStep.PREFETCH_ABORT
                } else {
                    execute(instruction)
                }
            }
        }
        totalCycles += cycles
        return cycles
    }

    private fun execute(instruction: Int) {
        if (!conditionPassed(instruction ushr 28)) {
            pc = (pc + 4) and PC_MASK
            cycles += S
            return
        }
        when ((instruction ushr 25) and 7) {
            0 -> when {
                instruction and 0x0FC000F0 == 0x00000090 -> multiply(instruction)
                // SWP (ARM2aS and later) and the other multiply-space encodings.
                instruction and 0x00000090 == 0x00000090 -> undefined()
                else -> dataProcessing(instruction)
            }
            1 -> dataProcessing(instruction)
            2 -> singleTransfer(instruction)
            3 -> if (instruction and 0x10 != 0) undefined() else singleTransfer(instruction)
            4 -> blockTransfer(instruction)
            5 -> branch(instruction)
            6 -> undefined() // LDC/STC: no coprocessor
            else -> if (instruction and 0x01000000 != 0) {
                exception(VECTOR_SWI, SVC, pc + 4, disableFiq = false)
                lastStep = ArmStep.SWI
            } else {
                undefined() // CDP/MRC/MCR: no coprocessor
            }
        }
    }

    private fun conditionPassed(condition: Int): Boolean = when (condition) {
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
        else -> false // NV: never
    }

    // ---------------------------------------------------------------- data processing

    private fun dataProcessing(instruction: Int) {
        val opcode = (instruction ushr 21) and 0xF
        val setFlags = instruction and S_FLAG != 0
        val rn = (instruction ushr 16) and 0xF
        val rd = (instruction ushr 12) and 0xF
        val registerShift = instruction and 0x02000010 == 0x10
        // R15 reads 4 further on when the shift amount comes from a register.
        val pcOffset = if (registerShift) 12 else 8
        val operand2 = operand2(instruction, pcOffset)
        if (registerShift) cycles += I
        // Rn = R15 gives the PC alone, without the status bits.
        val operand1 = if (rn == 15) (pc + pcOffset) and PC_MASK else r[rn]
        val carryIn = c
        var logical = false
        val result: Int
        var carry = c
        var overflow = v
        when (opcode) {
            AND, TST -> { result = operand1 and operand2; logical = true }
            EOR, TEQ -> { result = operand1 xor operand2; logical = true }
            SUB, CMP -> {
                result = operand1 - operand2
                carry = subtractCarry(operand1, operand2, true)
                overflow = subtractOverflow(operand1, operand2, result)
            }
            RSB -> {
                result = operand2 - operand1
                carry = subtractCarry(operand2, operand1, true)
                overflow = subtractOverflow(operand2, operand1, result)
            }
            ADD, CMN -> {
                result = operand1 + operand2
                carry = addCarry(operand1, operand2, false)
                overflow = addOverflow(operand1, operand2, result)
            }
            ADC -> {
                result = operand1 + operand2 + (if (carryIn) 1 else 0)
                carry = addCarry(operand1, operand2, carryIn)
                overflow = addOverflow(operand1, operand2, result)
            }
            SBC -> {
                result = operand1 - operand2 - (if (carryIn) 0 else 1)
                carry = subtractCarry(operand1, operand2, carryIn)
                overflow = subtractOverflow(operand1, operand2, result)
            }
            RSC -> {
                result = operand2 - operand1 - (if (carryIn) 0 else 1)
                carry = subtractCarry(operand2, operand1, carryIn)
                overflow = subtractOverflow(operand2, operand1, result)
            }
            ORR -> { result = operand1 or operand2; logical = true }
            MOV -> { result = operand2; logical = true }
            BIC -> { result = operand1 and operand2.inv(); logical = true }
            else -> { result = operand2.inv(); logical = true } // MVN
        }
        if (logical) carry = shifterCarry
        val compare = opcode in TST..CMN
        if (rd == 15) {
            if (compare) {
                // TSTP, TEQP, CMPP, CMNP: the result goes into the status bits.
                if (setFlags) setStatus(result, mode != USER)
                pc = (pc + 4) and PC_MASK
                cycles += S
                return
            }
            if (setFlags) setStatus(result, mode != USER)
            pc = result and PC_MASK
            cycles += 2 * S + N
            return
        }
        if (setFlags) {
            n = result < 0
            z = result == 0
            c = carry
            v = overflow
        }
        if (!compare) r[rd] = result
        pc = (pc + 4) and PC_MASK
        cycles += S
    }

    /** The second operand: a rotated immediate, or a shifted register. Sets [shifterCarry]. */
    private fun operand2(instruction: Int, pcOffset: Int): Int {
        if (instruction and IMMEDIATE != 0) {
            val rotate = ((instruction ushr 8) and 0xF) * 2
            val value = (instruction and 0xFF).rotateRight(rotate)
            shifterCarry = if (rotate == 0) c else value < 0
            return value
        }
        val rm = instruction and 0xF
        val value = if (rm == 15) ((pc + pcOffset) and PC_MASK) or psr else r[rm]
        val type = (instruction ushr 5) and 3
        if (instruction and 0x10 == 0) return shiftByImmediate(value, type, (instruction ushr 7) and 0x1F)
        val rs = (instruction ushr 8) and 0xF
        val amount = (if (rs == 15) ((pc + pcOffset) and PC_MASK) or psr else r[rs]) and 0xFF
        return shiftByRegister(value, type, amount)
    }

    private fun shiftByImmediate(value: Int, type: Int, amount: Int): Int = when (type) {
        LSL -> if (amount == 0) {
            shifterCarry = c
            value
        } else {
            shifterCarry = (value ushr (32 - amount)) and 1 != 0
            value shl amount
        }
        LSR -> if (amount == 0) { // LSR #32
            shifterCarry = value < 0
            0
        } else {
            shifterCarry = (value ushr (amount - 1)) and 1 != 0
            value ushr amount
        }
        ASR -> if (amount == 0) { // ASR #32
            shifterCarry = value < 0
            value shr 31
        } else {
            shifterCarry = (value shr (amount - 1)) and 1 != 0
            value shr amount
        }
        else -> if (amount == 0) { // RRX
            shifterCarry = value and 1 != 0
            (value ushr 1) or (if (c) Int.MIN_VALUE else 0)
        } else {
            shifterCarry = (value ushr (amount - 1)) and 1 != 0
            value.rotateRight(amount)
        }
    }

    private fun shiftByRegister(value: Int, type: Int, amount: Int): Int {
        if (amount == 0) {
            shifterCarry = c
            return value
        }
        return when (type) {
            LSL -> when {
                amount < 32 -> {
                    shifterCarry = (value ushr (32 - amount)) and 1 != 0
                    value shl amount
                }
                amount == 32 -> {
                    shifterCarry = value and 1 != 0
                    0
                }
                else -> {
                    shifterCarry = false
                    0
                }
            }
            LSR -> when {
                amount < 32 -> {
                    shifterCarry = (value ushr (amount - 1)) and 1 != 0
                    value ushr amount
                }
                amount == 32 -> {
                    shifterCarry = value < 0
                    0
                }
                else -> {
                    shifterCarry = false
                    0
                }
            }
            ASR -> if (amount < 32) {
                shifterCarry = (value shr (amount - 1)) and 1 != 0
                value shr amount
            } else {
                shifterCarry = value < 0
                value shr 31
            }
            else -> {
                val rotate = amount and 31
                if (rotate == 0) {
                    shifterCarry = value < 0
                    value
                } else {
                    shifterCarry = (value ushr (rotate - 1)) and 1 != 0
                    value.rotateRight(rotate)
                }
            }
        }
    }

    // ---------------------------------------------------------------- multiply

    private fun multiply(instruction: Int) {
        val rd = (instruction ushr 16) and 0xF
        val rn = (instruction ushr 12) and 0xF
        val rs = (instruction ushr 8) and 0xF
        val rm = instruction and 0xF
        val multiplier = register(rs)
        var result = register(rm) * multiplier
        if (instruction and ACCUMULATE != 0) result += register(rn)
        if (rd != 15) r[rd] = result
        if (instruction and S_FLAG != 0) {
            // The ARM2 leaves C meaningless and V alone; here C is left alone too.
            n = result < 0
            z = result == 0
        }
        // Booth's algorithm, two bits a cycle, stopping when the rest of Rs is zero.
        var remaining = multiplier
        var steps = 0
        do {
            remaining = remaining ushr 2
            steps++
        } while (remaining != 0 && steps < 16)
        pc = (pc + 4) and PC_MASK
        cycles += S + steps * I
    }

    // ---------------------------------------------------------------- LDR, STR

    private fun singleTransfer(instruction: Int) {
        val rn = (instruction ushr 16) and 0xF
        val rd = (instruction ushr 12) and 0xF
        val load = instruction and LOAD != 0
        val byte = instruction and BYTE != 0
        val preIndex = instruction and PRE_INDEX != 0
        val writeBack = instruction and WRITE_BACK != 0
        val offset = if (instruction and IMMEDIATE == 0) {
            instruction and 0xFFF
        } else {
            val rm = instruction and 0xF
            val value = if (rm == 15) ((pc + 8) and PC_MASK) or psr else r[rm]
            shiftByImmediate(value, (instruction ushr 5) and 3, (instruction ushr 7) and 0x1F)
        }
        val base = if (rn == 15) (pc + 8) and PC_MASK else r[rn]
        val offsetBase = if (instruction and UP != 0) base + offset else base - offset
        val address = if (preIndex) offsetBase else base
        // Post-indexed with W set: LDRT/STRT, a user-mode access from a privileged mode.
        val userAccess = !preIndex && writeBack
        val updateBase = !preIndex || writeBack
        val next = (pc + 4) and PC_MASK
        if (address and ADDRESS_LIMIT != 0) {
            addressException()
            return
        }
        if (userAccess) bus.privileged = false
        if (load) {
            val value = if (byte) {
                bus.readByte(address)
            } else {
                bus.readWord(address).rotateRight((address and 3) * 8)
            }
            val aborted = bus.abort()
            if (userAccess) bus.privileged = mode != USER
            if (updateBase && rn != 15) r[rn] = offsetBase
            cycles += S + N + I
            if (aborted) {
                dataAbort()
                return
            }
            if (rd == 15) {
                // The PC alone; the status bits stay.
                pc = value and PC_MASK
                cycles += S + N
            } else {
                r[rd] = value
                pc = next
            }
        } else {
            // R15 stores 12 on, with the status.
            val value = if (rd == 15) ((pc + 12) and PC_MASK) or psr else r[rd]
            if (byte) bus.writeByte(address, value and 0xFF) else bus.writeWord(address, value)
            val aborted = bus.abort()
            if (userAccess) bus.privileged = mode != USER
            if (updateBase && rn != 15) r[rn] = offsetBase
            cycles += 2 * N
            if (aborted) {
                dataAbort()
                return
            }
            pc = next
        }
    }

    // ---------------------------------------------------------------- LDM, STM

    private fun blockTransfer(instruction: Int) {
        val rn = (instruction ushr 16) and 0xF
        val list = instruction and 0xFFFF
        val load = instruction and LOAD != 0
        val up = instruction and UP != 0
        val preIndex = instruction and PRE_INDEX != 0
        val writeBack = instruction and WRITE_BACK != 0
        val psrOrUser = instruction and PSR_OR_USER != 0
        val count = list.countOneBits()
        val base = if (rn == 15) (pc + 8) and PC_MASK else r[rn]
        val newBase = if (up) base + 4 * count else base - 4 * count
        // Registers go lowest first to the lowest address.
        var address = when {
            up && preIndex -> base + 4
            up -> base
            preIndex -> newBase
            else -> newBase + 4
        }
        if (address and ADDRESS_LIMIT != 0) {
            addressException()
            return
        }
        val next = (pc + 4) and PC_MASK
        // With S and no R15 to load (or any STM), the user bank is transferred.
        val userBankTransfer = psrOrUser && (!load || list and 0x8000 == 0)
        var aborted = false
        var first = true
        if (load) {
            var loadedPc = -1
            for (i in 0..15) {
                if (list and (1 shl i) == 0) continue
                val value = bus.readWord(address and ADDRESS_MASK)
                if (bus.abort()) aborted = true
                if (first) {
                    // The base is written back after the first transfer.
                    if (writeBack && rn != 15) r[rn] = newBase
                    first = false
                }
                if (!aborted) {
                    when {
                        i == 15 -> loadedPc = value
                        userBankTransfer -> setUserRegister(i, value)
                        else -> r[i] = value
                    }
                }
                address += 4
            }
            cycles += count * S + N + I
            if (aborted) {
                dataAbort()
                return
            }
            if (loadedPc != -1) {
                if (psrOrUser) setStatus(loadedPc, mode != USER)
                pc = loadedPc and PC_MASK
                cycles += S + N
            } else {
                pc = next
            }
        } else {
            for (i in 0..15) {
                if (list and (1 shl i) == 0) continue
                val value = when {
                    i == 15 -> ((pc + 12) and PC_MASK) or psr
                    userBankTransfer -> userRegister(i)
                    else -> r[i]
                }
                bus.writeWord(address and ADDRESS_MASK, value)
                if (bus.abort()) aborted = true
                if (first) {
                    // A base stored first is the old one; stored later, the new one.
                    if (writeBack && rn != 15) r[rn] = newBase
                    first = false
                }
                address += 4
            }
            if (count == 0 && writeBack && rn != 15) r[rn] = newBase
            cycles += (count - 1).coerceAtLeast(0) * S + 2 * N
            if (aborted) {
                dataAbort()
                return
            }
            pc = next
        }
    }

    private fun userRegister(index: Int): Int = when {
        index < 8 || mode == USER -> r[index]
        mode == FIQ -> userBank[index - 8]
        index < 13 -> r[index]
        else -> userBank[index - 8]
    }

    private fun setUserRegister(index: Int, value: Int) {
        when {
            index < 8 || mode == USER -> r[index] = value
            mode == FIQ -> userBank[index - 8] = value
            index < 13 -> r[index] = value
            else -> userBank[index - 8] = value
        }
    }

    // ---------------------------------------------------------------- branches and exceptions

    private fun branch(instruction: Int) {
        val offset = (instruction shl 8) shr 6 // sign-extended, times 4
        if (instruction and LINK != 0) r[14] = ((pc + 4) and PC_MASK) or psr
        pc = (pc + 8 + offset) and PC_MASK
        cycles += 2 * S + N
    }

    private fun undefined() {
        exception(VECTOR_UNDEFINED, SVC, pc + 4, disableFiq = false)
        lastStep = ArmStep.UNDEFINED
    }

    private fun dataAbort() {
        exception(VECTOR_DATA_ABORT, SVC, pc + 8, disableFiq = false)
        lastStep = ArmStep.DATA_ABORT
    }

    private fun addressException() {
        exception(VECTOR_ADDRESS_EXCEPTION, SVC, pc + 8, disableFiq = false)
        lastStep = ArmStep.ADDRESS_EXCEPTION
    }

    /** Enter [newMode] at [vector], with R14 = [returnAddress] and the old status. */
    private fun exception(vector: Int, newMode: Int, returnAddress: Int, disableFiq: Boolean) {
        val link = (returnAddress and PC_MASK) or psr
        switchMode(newMode)
        r[14] = link
        irqMask = true
        if (disableFiq) fiqMask = true
        pc = vector
        bus.privileged = true
        cycles += 2 * S + N
    }

    // ---------------------------------------------------------------- status and modes

    /** Take the status from bits of [value]; outside user mode, I, F and the mode too. */
    private fun setStatus(value: Int, privileged: Boolean) {
        n = value and N_BIT != 0
        z = value and Z_BIT != 0
        c = value and C_BIT != 0
        v = value and V_BIT != 0
        if (privileged) {
            irqMask = value and I_BIT != 0
            fiqMask = value and F_BIT != 0
            switchMode(value and 3)
            bus.privileged = mode != USER
        }
    }

    private fun switchMode(newMode: Int) {
        if (newMode == mode) return
        // Put away the current mode's banked registers.
        when (mode) {
            FIQ -> r.copyInto(fiqBank, 0, 8, 15)
            else -> {
                r.copyInto(userBank, 0, 8, 13)
                when (mode) {
                    USER -> r.copyInto(userBank, 5, 13, 15)
                    IRQ -> r.copyInto(irqBank, 0, 13, 15)
                    else -> r.copyInto(svcBank, 0, 13, 15)
                }
            }
        }
        when (newMode) {
            FIQ -> fiqBank.copyInto(r, 8)
            else -> {
                userBank.copyInto(r, 8, 0, 5)
                when (newMode) {
                    USER -> userBank.copyInto(r, 13, 5, 7)
                    IRQ -> irqBank.copyInto(r, 13)
                    else -> svcBank.copyInto(r, 13)
                }
            }
        }
        mode = newMode
    }

    private fun addCarry(a: Int, b: Int, carryIn: Boolean): Boolean {
        val sum = (a.toLong() and 0xFFFFFFFFL) + (b.toLong() and 0xFFFFFFFFL) + (if (carryIn) 1 else 0)
        return sum ushr 32 != 0L
    }

    /** ARM carry for a - b - !carryIn: set when no borrow. */
    private fun subtractCarry(a: Int, b: Int, carryIn: Boolean): Boolean {
        val difference = (a.toLong() and 0xFFFFFFFFL) - (b.toLong() and 0xFFFFFFFFL) - (if (carryIn) 0 else 1)
        return difference >= 0
    }

    private fun addOverflow(a: Int, b: Int, result: Int): Boolean = (a xor result) and (b xor result) < 0

    private fun subtractOverflow(a: Int, b: Int, result: Int): Boolean = (a xor b) and (a xor result) < 0

    companion object {
        const val USER = 0
        const val FIQ = 1
        const val IRQ = 2
        const val SVC = 3

        const val N_BIT = 1 shl 31
        const val Z_BIT = 1 shl 30
        const val C_BIT = 1 shl 29
        const val V_BIT = 1 shl 28
        const val I_BIT = 1 shl 27
        const val F_BIT = 1 shl 26
        const val PC_MASK = 0x03FFFFFC
        const val ADDRESS_MASK = 0x03FFFFFF

        /** Bits that must be clear in a data transfer's address. */
        const val ADDRESS_LIMIT = 0x7C000000.toInt() or Int.MIN_VALUE

        const val VECTOR_RESET = 0x00
        const val VECTOR_UNDEFINED = 0x04
        const val VECTOR_SWI = 0x08
        const val VECTOR_PREFETCH_ABORT = 0x0C
        const val VECTOR_DATA_ABORT = 0x10
        const val VECTOR_ADDRESS_EXCEPTION = 0x14
        const val VECTOR_IRQ = 0x18
        const val VECTOR_FIQ = 0x1C

        /** Clocks per cycle type. */
        private const val S = 1
        private const val N = 2
        private const val I = 1

        private const val AND = 0x0
        private const val EOR = 0x1
        private const val SUB = 0x2
        private const val RSB = 0x3
        private const val ADD = 0x4
        private const val ADC = 0x5
        private const val SBC = 0x6
        private const val RSC = 0x7
        private const val TST = 0x8
        private const val TEQ = 0x9
        private const val CMP = 0xA
        private const val CMN = 0xB
        private const val ORR = 0xC
        private const val MOV = 0xD
        private const val BIC = 0xE

        private const val LSL = 0
        private const val LSR = 1
        private const val ASR = 2

        private const val IMMEDIATE = 1 shl 25
        private const val PRE_INDEX = 1 shl 24
        private const val UP = 1 shl 23
        private const val BYTE = 1 shl 22
        private const val PSR_OR_USER = 1 shl 22
        private const val WRITE_BACK = 1 shl 21
        private const val LOAD = 1 shl 20
        private const val S_FLAG = 1 shl 20
        private const val ACCUMULATE = 1 shl 21
        private const val LINK = 1 shl 24
    }
}

/** What one [Arm2.step] did. */
enum class ArmStep { INSTRUCTION, IRQ, FIQ, SWI, UNDEFINED, PREFETCH_ABORT, DATA_ABORT, ADDRESS_EXCEPTION, RESET }

/** R0-R14 of the current mode, the PC and the status, for inspection. */
data class ArmState(val registers: List<Int>, val pc: Int, val psr: Int) {
    val mode: Int get() = psr and 3

    /** The status as `NZCVIF` with capitals for bits set, and the mode: `nZcvIf SVC`. */
    val flags: String
        get() = "NZCVIF".mapIndexed { i, ch -> if (psr and (1 shl (31 - i)) != 0) ch else ch.lowercaseChar() }
            .joinToString("") + " " + MODE_NAMES[mode]

    val summary: String
        get() = buildString {
            for (i in 0..14) {
                append(if (i < 10) "R$i =" else "R$i=").append(hex8(registers[i]))
                append(if (i % 4 == 3) "\n" else "  ")
            }
            append("PC =").append(hex8(pc)).append("  ").append(flags)
        }

    companion object {
        val MODE_NAMES = listOf("USR", "FIQ", "IRQ", "SVC")
    }
}

internal fun hex8(value: Int): String = value.toUInt().toString(16).uppercase().padStart(8, '0')
