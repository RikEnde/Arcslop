// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.cpu

/**
 * ARM2 disassembly in the syntax of Acorn's assemblers and BASIC V: `MOVS PC,R14`,
 * `LDMFD R13!,{R0-R3,PC}^`, `SWI &4001F`, hex with `&`.
 *
 * It reads memory through [peek], a word at a time, which must have no side
 * effects. [swiNames] names SWI numbers, and [labels] the addresses that
 * branches and PC-relative loads go to.
 */
class Disassembler(
    private val peek: (Int) -> Int,
    private val swiNames: (Int) -> String? = { null },
    private val labels: (Int) -> String? = { null },
) {
    /** A listing from [start] to [end] inclusive, one word a line: `03800000  EA00010E  B &3800440`. */
    fun listing(start: Int, end: Int): String = buildString {
        var address = start and 3.inv()
        while (address <= end) {
            val word = peek(address)
            append(hex8(address)).append("  ").append(hex8(word)).append("  ").append(disassemble(word, address))
            append('\n')
            address += 4
        }
    }.trimEnd()

    fun disassemble(instruction: Int, address: Int): String = Companion.disassemble(instruction, address, swiNames, labels)

    /** The instruction at [address]. */
    fun instruction(address: Int): DisassembledInstruction {
        val a = address and Arm2.PC_MASK
        val word = peek(a)
        return DisassembledInstruction(a, word, disassemble(word, a), target(word, a))
    }

    /** [count] instructions from [address] on. */
    fun instructions(address: Int, count: Int): List<DisassembledInstruction> =
        (0 until count).map { instruction(address + 4 * it) }

    companion object {
        private val CONDITIONS = listOf("EQ", "NE", "CS", "CC", "MI", "PL", "VS", "VC", "HI", "LS", "GE", "LT", "GT", "LE", "", "NV")
        private val OPCODES = listOf("AND", "EOR", "SUB", "RSB", "ADD", "ADC", "SBC", "RSC", "TST", "TEQ", "CMP", "CMN", "ORR", "MOV", "BIC", "MVN")
        private val SHIFTS = listOf("LSL", "LSR", "ASR", "ROR")

        fun register(index: Int): String = when (index) {
            15 -> "PC"
            else -> "R$index"
        }

        private fun hex(value: Int): String = "&" + value.toUInt().toString(16).uppercase()

        /** Where [instruction] at [address] branches or loads from, PC-relative; null for anything else. */
        fun target(instruction: Int, address: Int): Int? = when ((instruction ushr 25) and 7) {
            5 -> (address + 8 + ((instruction shl 8) shr 6)) and 0x03FFFFFC
            2 -> if ((instruction ushr 16) and 0xF == 15 && instruction and (1 shl 24) != 0 && instruction and (1 shl 21) == 0) {
                val offset = instruction and 0xFFF
                (address + 8 + if (instruction and (1 shl 23) != 0) offset else -offset) and 0x03FFFFFF
            } else {
                null
            }
            else -> null
        }

        fun disassemble(
            instruction: Int,
            address: Int,
            swiNames: (Int) -> String? = { null },
            labels: (Int) -> String? = { null },
        ): String {
            val condition = CONDITIONS[instruction ushr 28]
            return when ((instruction ushr 25) and 7) {
                0 -> when {
                    instruction and 0x0FC000F0 == 0x00000090 -> multiply(instruction, condition)
                    instruction and 0x90 == 0x90 -> undefined(instruction)
                    else -> dataProcessing(instruction, condition)
                }
                1 -> dataProcessing(instruction, condition)
                2 -> transfer(instruction, condition, address, labels)
                3 -> if (instruction and 0x10 != 0) undefined(instruction) else transfer(instruction, condition, address, labels)
                4 -> block(instruction, condition)
                5 -> {
                    val target = (address + 8 + ((instruction shl 8) shr 6)) and 0x03FFFFFC
                    (if (instruction and (1 shl 24) != 0) "BL" else "B") + condition + " " + (labels(target) ?: hex(target))
                }
                6 -> "LDC/STC" + condition + " (coprocessor)"
                else -> if (instruction and (1 shl 24) != 0) {
                    val number = instruction and 0xFFFFFF
                    "SWI$condition " + (swiNames(number) ?: hex(number))
                } else {
                    "CDP/MRC/MCR$condition (coprocessor)"
                }
            }
        }

        private fun undefined(instruction: Int) = "Undefined " + hex(instruction)

        private fun operand2(instruction: Int): String {
            if (instruction and (1 shl 25) != 0) {
                val rotate = ((instruction ushr 8) and 0xF) * 2
                return "#" + hex((instruction and 0xFF).rotateRight(rotate))
            }
            return shiftedRegister(instruction)
        }

        private fun shiftedRegister(instruction: Int): String {
            val rm = register(instruction and 0xF)
            val type = (instruction ushr 5) and 3
            if (instruction and 0x10 != 0) return "$rm,${SHIFTS[type]} ${register((instruction ushr 8) and 0xF)}"
            val amount = (instruction ushr 7) and 0x1F
            return when {
                amount == 0 && type == 0 -> rm
                amount == 0 && type == 3 -> "$rm,RRX"
                amount == 0 -> "$rm,${SHIFTS[type]} #32"
                else -> "$rm,${SHIFTS[type]} #$amount"
            }
        }

        private fun dataProcessing(instruction: Int, condition: String): String {
            val opcode = (instruction ushr 21) and 0xF
            val s = instruction and (1 shl 20) != 0
            val rn = register((instruction ushr 16) and 0xF)
            val rdIndex = (instruction ushr 12) and 0xF
            val rd = register(rdIndex)
            val name = OPCODES[opcode] + condition
            return when (opcode) {
                in 8..11 -> {
                    // TSTP and friends write the status: Rd is R15.
                    val p = if (rdIndex == 15) "P" else ""
                    "$name$p $rn,${operand2(instruction)}"
                }
                13, 15 -> "$name${if (s) "S" else ""} $rd,${operand2(instruction)}"
                else -> "$name${if (s) "S" else ""} $rd,$rn,${operand2(instruction)}"
            }
        }

        private fun multiply(instruction: Int, condition: String): String {
            val s = if (instruction and (1 shl 20) != 0) "S" else ""
            val rd = register((instruction ushr 16) and 0xF)
            val rn = register((instruction ushr 12) and 0xF)
            val rs = register((instruction ushr 8) and 0xF)
            val rm = register(instruction and 0xF)
            return if (instruction and (1 shl 21) != 0) "MLA$condition$s $rd,$rm,$rs,$rn" else "MUL$condition$s $rd,$rm,$rs"
        }

        private fun transfer(instruction: Int, condition: String, address: Int, labels: (Int) -> String?): String {
            val load = instruction and (1 shl 20) != 0
            val byte = if (instruction and (1 shl 22) != 0) "B" else ""
            val pre = instruction and (1 shl 24) != 0
            val up = instruction and (1 shl 23) != 0
            val writeBack = instruction and (1 shl 21) != 0
            val rnIndex = (instruction ushr 16) and 0xF
            val rn = register(rnIndex)
            val rd = register((instruction ushr 12) and 0xF)
            val t = if (!pre && writeBack) "T" else ""
            val name = (if (load) "LDR" else "STR") + condition + byte + t
            val sign = if (up) "" else "-"
            if (instruction and (1 shl 25) == 0) {
                val offset = instruction and 0xFFF
                if (rnIndex == 15 && pre && !writeBack) {
                    val target = (address + 8 + if (up) offset else -offset) and 0x03FFFFFF
                    return "$name $rd,${labels(target) ?: hex(target)}"
                }
                val offsetText = if (offset == 0) "" else ",#$sign${hex(offset)}"
                return if (pre) "$name $rd,[$rn$offsetText]${if (writeBack) "!" else ""}" else "$name $rd,[$rn]$offsetText"
            }
            val offsetText = ",$sign${shiftedRegister(instruction)}"
            return if (pre) "$name $rd,[$rn$offsetText]${if (writeBack) "!" else ""}" else "$name $rd,[$rn]$offsetText"
        }

        private fun block(instruction: Int, condition: String): String {
            val load = instruction and (1 shl 20) != 0
            val pre = instruction and (1 shl 24) != 0
            val up = instruction and (1 shl 23) != 0
            val rnIndex = (instruction ushr 16) and 0xF
            val mode = (if (up) "I" else "D") + (if (pre) "B" else "A")
            // R13 gets the stack names: LDMFD and STMFD.
            val stackMode = when {
                rnIndex != 13 -> mode
                load -> mapOf("IA" to "FD", "IB" to "ED", "DA" to "FA", "DB" to "EA")[mode]!!
                else -> mapOf("DB" to "FD", "DA" to "ED", "IB" to "FA", "IA" to "EA")[mode]!!
            }
            val name = (if (load) "LDM" else "STM") + condition + stackMode
            val writeBack = if (instruction and (1 shl 21) != 0) "!" else ""
            val hat = if (instruction and (1 shl 22) != 0) "^" else ""
            return "$name ${register(rnIndex)}$writeBack,{${registerList(instruction and 0xFFFF)}}$hat"
        }

        private fun registerList(list: Int): String {
            val parts = mutableListOf<String>()
            var i = 0
            while (i < 16) {
                if (list and (1 shl i) == 0) {
                    i++
                    continue
                }
                var j = i
                while (j < 15 && list and (1 shl (j + 1)) != 0) j++
                parts += when {
                    j == i -> register(i)
                    j == i + 1 -> register(i) + "," + register(j)
                    else -> register(i) + "-" + register(j)
                }
                i = j + 1
            }
            return parts.joinToString(",")
        }
    }
}

/** One instruction: its [address], the [word], its [text], and where it branches or loads from, if it does. */
data class DisassembledInstruction(val address: Int, val word: Int, val text: String, val target: Int?) {
    override fun toString(): String = hex8(address) + "  " + hex8(word) + "  " + text
}
