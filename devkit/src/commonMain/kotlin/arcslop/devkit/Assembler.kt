// SPDX-FileCopyrightText: 2026 The Beebslop contributors
// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.devkit

/** Machine code from [Assembler.assemble]: [code] runs from [start]. [symbols] are its labels and constants. */
class Assembly(val start: Int, val code: ByteArray, val symbols: Map<String, Int>) {
    /** The address after the last byte. */
    val end: Int get() = start + code.size
}

/**
 * An ARM2 assembler for the syntax of BBC BASIC V's inline assembler, so code
 * moves between a BASIC program's `[ ... ]` and a source file unchanged:
 *
 * ```
 *         P% = &8000
 * .start  ADR R0, text
 *         SWI "OS_Write0"
 *         SWI "OS_NewLine"
 *         SWI "OS_Exit"
 * .text   EQUS "Hello" : EQUB 0
 *         ALIGN
 * ```
 *
 * - `.name` is a label, at the address in P%. It can share a line with an instruction.
 * - `name = expression` sets a constant, and `P% = expression` sets where code
 *   goes next. P% starts at &8000, where RISC OS runs an application.
 * - `:` separates statements. `;` or `\` starts a comment, which runs to the
 *   end of the line (in BASIC it stops at the next `:`).
 * - The ARM2's instructions: data processing (with `S`, and `P` on TST, TEQ,
 *   CMP and CMN), MUL and MLA, LDR and STR (with `B` and `T`), LDM and STM
 *   (IA, IB, DA, DB or FD, ED, FA, EA, with `!` and `^`), B, BL and SWI, each
 *   with a condition. ADR puts an address in a register with one ADD or SUB
 *   from PC. No SWP or coprocessor instructions, as on the ARM2.
 * - Registers are R0-R15, PC, and LR and SP for R14 and R13.
 * - Operands are BASIC expressions; see [Expression]. `SWI "OS_WriteC"`
 *   names an operating system SWI; `X` in front sets the X bit.
 * - `EQUB`, `EQUW`, `EQUD` and `EQUS` (or `DCB`, `DCW`, `DCD` and `DCS`)
 *   store 1, 2 and 4 bytes, and a string. Each can take a list separated by
 *   commas, which BASIC's can't. `ALIGN` moves P% on to a word boundary.
 * - `OPT` is accepted and ignored: there is no listing, and every pass is checked.
 *
 * Mnemonics and register names may be any case; labels are case sensitive.
 * Several passes, as in BASIC with `FOR pass = 0 TO 2 STEP 2`, so a label can
 * be used before it is defined. Unlike BASIC, each name can be set once (P%
 * apart), and every mistake is an error with its line number.
 */
object Assembler {
    /** Where code goes if the source doesn't set P%: where RISC OS runs an application. */
    const val DEFAULT_START = 0x8000

    /**
     * @throws SourceError for the first mistake found.
     */
    fun assemble(source: String): Assembly {
        val statements = split(source)
        var pass = Pass(null, strict = false).apply { run(statements) }
        for (count in 2..MAX_PASSES) {
            if (pass.unresolvedUses == 0) break
            val next = Pass(pass, strict = false).apply { run(statements) }
            if (next.unresolvedUses >= pass.unresolvedUses) break
            pass = next
        }
        return Pass(pass, strict = true).apply { run(statements) }.result()
    }

    private const val MAX_PASSES = 16
    private const val ADDRESS_LIMIT = 0x4000000

    private class Statement(val line: Int, val text: String)

    /** Every statement in [source], in order, without comments. */
    private fun split(source: String): List<Statement> {
        val statements = mutableListOf<Statement>()
        for ((index, line) in source.lines().withIndex()) {
            var inString = false
            var start = 0
            fun add(end: Int) {
                val text = line.substring(start, end).trim()
                if (text.isNotEmpty()) statements += Statement(index + 1, text)
            }
            var i = 0
            while (i < line.length) {
                val c = line[i]
                when {
                    c == '"' -> inString = !inString
                    inString -> {}
                    c == ':' -> { add(i); start = i + 1 }
                    c == '\\' || c == ';' -> break
                }
                i++
            }
            add(i)
        }
        return statements
    }

    // ---------------------------------------------------------------- mnemonics

    private enum class Kind { DATA, COMPARE, MOVE, MULTIPLY, TRANSFER, BLOCK, BRANCH, SWI, ADR }

    private class Mnemonic(val name: String, val kind: Kind, val code: Int)

    private val MNEMONICS = listOf(
        Mnemonic("AND", Kind.DATA, 0), Mnemonic("EOR", Kind.DATA, 1), Mnemonic("SUB", Kind.DATA, 2),
        Mnemonic("RSB", Kind.DATA, 3), Mnemonic("ADD", Kind.DATA, 4), Mnemonic("ADC", Kind.DATA, 5),
        Mnemonic("SBC", Kind.DATA, 6), Mnemonic("RSC", Kind.DATA, 7), Mnemonic("TST", Kind.COMPARE, 8),
        Mnemonic("TEQ", Kind.COMPARE, 9), Mnemonic("CMP", Kind.COMPARE, 10), Mnemonic("CMN", Kind.COMPARE, 11),
        Mnemonic("ORR", Kind.DATA, 12), Mnemonic("MOV", Kind.MOVE, 13), Mnemonic("BIC", Kind.DATA, 14),
        Mnemonic("MVN", Kind.MOVE, 15), Mnemonic("MUL", Kind.MULTIPLY, 0), Mnemonic("MLA", Kind.MULTIPLY, 1),
        Mnemonic("LDR", Kind.TRANSFER, 1), Mnemonic("STR", Kind.TRANSFER, 0), Mnemonic("LDM", Kind.BLOCK, 1),
        Mnemonic("STM", Kind.BLOCK, 0), Mnemonic("SWI", Kind.SWI, 0), Mnemonic("ADR", Kind.ADR, 0),
        // BL before B, so BLEQ is BL EQ; BLE still falls back to B LE.
        Mnemonic("BL", Kind.BRANCH, 1), Mnemonic("B", Kind.BRANCH, 0),
    )

    private val CONDITIONS = mapOf(
        "EQ" to 0, "NE" to 1, "CS" to 2, "HS" to 2, "CC" to 3, "LO" to 3, "MI" to 4, "PL" to 5, "VS" to 6,
        "VC" to 7, "HI" to 8, "LS" to 9, "GE" to 10, "LT" to 11, "GT" to 12, "LE" to 13, "AL" to 14, "NV" to 15,
    )

    /** Block transfer modes as (pre-index, up) for loads; stores mirror the stack names. */
    private val LOAD_MODES = mapOf(
        "IA" to (false to true), "IB" to (true to true), "DA" to (false to false), "DB" to (true to false),
        "FD" to (false to true), "ED" to (true to true), "FA" to (false to false), "EA" to (true to false),
    )
    private val STORE_MODES = mapOf(
        "IA" to (false to true), "IB" to (true to true), "DA" to (false to false), "DB" to (true to false),
        "FD" to (true to false), "ED" to (false to false), "FA" to (true to true), "EA" to (false to true),
    )

    /** An instruction's mnemonic taken apart: `LDMNEFD` is LDM, condition NE, suffix FD. */
    private class Decoded(val mnemonic: Mnemonic, val condition: Int, val suffix: String)

    private fun decode(word: String): Decoded? {
        for (mnemonic in MNEMONICS) {
            if (!word.startsWith(mnemonic.name)) continue
            var rest = word.substring(mnemonic.name.length)
            var condition = 14
            CONDITIONS.entries.firstOrNull { rest.startsWith(it.key) }?.let { (name, code) ->
                // A condition, unless the letters are the suffix on their own (LDMEA, LDMFA).
                if (suffixAllowed(mnemonic.kind, rest.substring(name.length)) || !suffixAllowed(mnemonic.kind, rest)) {
                    condition = code
                    rest = rest.substring(name.length)
                }
            }
            if (suffixAllowed(mnemonic.kind, rest)) return Decoded(mnemonic, condition, rest)
            // BASIC also takes the S before the condition: ADDSEQ.
            if (mnemonic.kind in setOf(Kind.DATA, Kind.MOVE, Kind.MULTIPLY) && rest.startsWith("S")) {
                CONDITIONS[rest.substring(1)]?.let { return Decoded(mnemonic, it, "S") }
            }
        }
        return null
    }

    private fun suffixAllowed(kind: Kind, suffix: String): Boolean = when (kind) {
        Kind.DATA, Kind.MOVE, Kind.MULTIPLY -> suffix == "" || suffix == "S"
        Kind.COMPARE -> suffix == "" || suffix == "S" || suffix == "P"
        Kind.TRANSFER -> suffix in setOf("", "B", "T", "BT", "TB")
        Kind.BLOCK -> suffix in LOAD_MODES
        Kind.BRANCH, Kind.SWI, Kind.ADR -> suffix == ""
    }

    // ---------------------------------------------------------------- passes

    /**
     * One pass over the source. Each after the first gets the one before, for
     * the names further on. A [strict] pass reports any name that is still unknown.
     */
    private class Pass(private val previous: Pass?, private val strict: Boolean) {
        val names = mutableMapOf<String, Int>()
        private val definedAt = mutableMapOf<String, Int>()
        val unresolved = mutableSetOf<String>()
        private var pc = DEFAULT_START

        /** Expressions that used a name not yet known. */
        var unresolvedUses = 0
            private set

        private val memory = HashMap<Int, Int>()
        private var line = 0

        fun run(statements: List<Statement>) {
            for (statement in statements) {
                line = statement.line
                try {
                    statement(statement.text)
                } catch (e: IllegalArgumentException) {
                    throw SourceError(line, e.message ?: "Syntax error")
                }
            }
        }

        fun result(): Assembly {
            if (memory.isEmpty()) throw SourceError(line, "Nothing was assembled")
            val start = memory.keys.min()
            val end = memory.keys.max() + 1
            val code = ByteArray(end - start) { (memory[start + it] ?: 0).toByte() }
            return Assembly(start, code, names.filterKeys { it != "P%" })
        }

        private fun statement(text: String) {
            var rest = text
            while (rest.startsWith('.')) {
                val name = rest.drop(1).takeWhile { Expression.isNameChar(it) }
                    .let { if (rest.getOrNull(it.length + 1) == '%') "$it%" else it }
                if (name.isEmpty() || !Expression.isNameStart(name[0])) throw IllegalArgumentException("Bad label name after '.'")
                define(name, pc, resolved = true)
                rest = rest.drop(1 + name.length).trimStart()
            }
            if (rest.isEmpty()) return
            ASSIGNMENT.matchEntire(rest)?.let { match ->
                assign(match.groupValues[1], match.groupValues[2])
                return
            }
            val word = rest.takeWhile { it.isLetter() }.uppercase()
            val operand = rest.substring(word.length).trim()
            when (word) {
                "EQUB", "DCB" -> data(1, operand, word)
                "EQUW", "DCW" -> data(2, operand, word)
                "EQUD", "DCD" -> data(4, operand, word)
                "EQUS", "DCS" -> string(operand, word)
                "ALIGN" -> {
                    if (operand.isNotEmpty()) throw IllegalArgumentException("ALIGN takes no operand")
                    pc = (pc + 3) and 3.inv()
                }
                // OPT sets BASIC's listing and error options; often from a loop variable.
                "OPT" -> {}
                else -> {
                    val decoded = decode(word) ?: throw IllegalArgumentException("Not an instruction: $rest")
                    if (pc and 3 != 0) throw IllegalArgumentException("An instruction at ${hex(pc)}, which isn't a word boundary: put ALIGN before it")
                    emitWord(instruction(decoded, operand))
                }
            }
        }

        private fun assign(name: String, expression: String) {
            val value = Expression(expression, ::lookup)
            val number = value.number()
            if (name == "P%") {
                // Code can't move between passes, so P% must be known in the first.
                if (value.unresolved) {
                    throw IllegalArgumentException("P% can't use ${value.unknownNames.first()}: set it before this line")
                }
                if (number !in 0 until ADDRESS_LIMIT) throw IllegalArgumentException("P% must be from &0 to &3FFFFFF, not ${hex(number)}")
                pc = number
                return
            }
            if (value.unresolved) {
                if (strict) unknown(value)
                unresolvedUses++
            }
            define(name, number, resolved = !value.unresolved)
        }

        private fun define(name: String, value: Int, resolved: Boolean) {
            if (name == "P%") throw IllegalArgumentException("P% can't be a label")
            definedAt[name]?.let { throw IllegalArgumentException("$name is already defined, on line $it") }
            definedAt[name] = line
            names[name] = value
            if (!resolved) unresolved += name
            val before = previous?.names?.get(name)
            if (before != null && before != value && name !in previous!!.unresolved) {
                throw IllegalArgumentException("$name moved from ${hex(before)} to ${hex(value)} between passes")
            }
        }

        private fun lookup(name: String): Int? = when {
            name == "P%" -> pc
            name in names -> names[name].takeIf { name !in unresolved }
            // A name further on, as the pass before found it.
            else -> previous?.let { pass -> pass.names[name].takeIf { name !in pass.unresolved } }
        }

        private fun unknown(value: Expression): Nothing =
            throw IllegalArgumentException("No such label or constant: ${value.unknownNames.first()}")

        /**
         * Works out [text], and whether it was known. A value that isn't known
         * yet is 0, which every operand accepts, so a guess can't be reported
         * as out of range; a strict pass reports the unknown name instead.
         */
        private fun evaluate(text: String): Pair<Int, Boolean> {
            if (text.isBlank()) throw IllegalArgumentException("Missing a value")
            val value = Expression(text, ::lookup)
            val number = value.number()
            if (!value.unresolved) return number to true
            if (strict) unknown(value)
            unresolvedUses++
            return 0 to false
        }

        private fun emit(byte: Int) {
            if (pc !in 0 until ADDRESS_LIMIT) throw IllegalArgumentException("The code runs past &3FFFFFF")
            if (memory.put(pc, byte and 0xFF) != null) throw IllegalArgumentException("${hex(pc)} is assembled twice")
            pc++
        }

        private fun emitWord(word: Int) = repeat(4) { emit(word ushr (8 * it)) }

        private fun data(bytes: Int, operand: String, word: String) {
            if (operand.isBlank()) throw IllegalArgumentException("$word needs a value")
            val (min, max) = when (bytes) {
                1 -> -0x80L to 0xFFL
                2 -> -0x8000L to 0xFFFFL
                else -> Int.MIN_VALUE.toLong() to 0xFFFFFFFFL
            }
            for (item in splitTopLevel(operand)) {
                val (value, _) = evaluate(item)
                if (value.toLong() !in min..max) throw IllegalArgumentException("${hex(value)} doesn't fit in $word")
                repeat(bytes) { emit(value ushr (8 * it)) }
            }
        }

        private fun string(operand: String, word: String) {
            if (operand.isBlank()) throw IllegalArgumentException("$word needs a string")
            for (item in splitTopLevel(operand)) {
                val value = Expression(item, ::lookup)
                val text = value.string()
                if (value.unresolved) {
                    if (strict) unknown(value)
                    unresolvedUses++
                }
                text.forEach { emit(it.code) }
            }
        }

        // ------------------------------------------------------------ instructions

        private fun instruction(decoded: Decoded, operand: String): Int {
            val condition = decoded.condition shl 28
            val parts = if (operand.isEmpty()) emptyList() else splitTopLevel(operand)
            val name = decoded.mnemonic.name
            fun need(count: Int, form: String) {
                if (parts.size != count) throw IllegalArgumentException("$name needs $form")
            }
            val s = if (decoded.suffix == "S") 1 shl 20 else 0
            return condition or when (decoded.mnemonic.kind) {
                Kind.MOVE -> {
                    if (parts.size < 2) throw IllegalArgumentException("$name needs Rd, operand")
                    (decoded.mnemonic.code shl 21) or s or (register(parts[0]) shl 12) or operand2(parts.drop(1))
                }
                Kind.COMPARE -> {
                    if (parts.size < 2) throw IllegalArgumentException("$name needs Rn, operand")
                    // The S bit is always set; P writes the result to the PSR through R15.
                    val rd = if (decoded.suffix == "P") 15 shl 12 else 0
                    (decoded.mnemonic.code shl 21) or (1 shl 20) or (register(parts[0]) shl 16) or rd or operand2(parts.drop(1))
                }
                Kind.DATA -> {
                    if (parts.size < 3) throw IllegalArgumentException("$name needs Rd, Rn, operand")
                    (decoded.mnemonic.code shl 21) or s or (register(parts[0]) shl 12) or (register(parts[1]) shl 16) or
                        operand2(parts.drop(2))
                }
                Kind.MULTIPLY -> {
                    val accumulate = decoded.mnemonic.code == 1
                    if (accumulate) need(4, "Rd, Rm, Rs, Rn") else need(3, "Rd, Rm, Rs")
                    val rd = register(parts[0])
                    val rm = register(parts[1])
                    if (rd == 15) throw IllegalArgumentException("$name can't write to PC")
                    if (rd == rm) throw IllegalArgumentException("$name needs Rd and Rm to differ (R$rd)")
                    val rn = if (accumulate) register(parts[3]) shl 12 else 0
                    (if (accumulate) 1 shl 21 else 0) or s or (rd shl 16) or rn or (register(parts[2]) shl 8) or 0x90 or rm
                }
                Kind.TRANSFER -> transfer(decoded, operand)
                Kind.BLOCK -> block(decoded, operand)
                Kind.BRANCH -> {
                    need(1, "an address")
                    val (target, known) = evaluate(parts[0])
                    val offset = if (known) target - (pc + 8) else 0
                    if (offset and 3 != 0) throw IllegalArgumentException("$name to ${hex(target)}, which isn't a word boundary")
                    if (offset !in -0x2000000 until 0x2000000) throw IllegalArgumentException("$name to ${hex(target)} is out of range")
                    0x0A000000 or (decoded.mnemonic.code shl 24) or ((offset shr 2) and 0xFFFFFF)
                }
                Kind.SWI -> {
                    if (operand.isEmpty()) throw IllegalArgumentException("SWI needs a number or a name")
                    0x0F000000 or swiNumber(operand)
                }
                Kind.ADR -> {
                    need(2, "Rd, address")
                    val (target, known) = evaluate(parts[1])
                    val offset = if (known) target - (pc + 8) else 0
                    val (opcode, magnitude) = if (offset >= 0) 4 to offset else 2 to -offset
                    val immediate = encodeImmediate(magnitude)
                        ?: throw IllegalArgumentException("ADR can't reach ${hex(target)} with one instruction (${hex(offset)} from PC)")
                    (1 shl 25) or (opcode shl 21) or (15 shl 16) or (register(parts[0]) shl 12) or immediate
                }
            }
        }

        /** The second operand of a data processing instruction, from its parts after the registers. */
        private fun operand2(parts: List<String>): Int {
            val first = parts[0]
            if (first.startsWith('#')) {
                if (parts.size > 1) throw IllegalArgumentException("Unexpected ${parts[1]} after an immediate value")
                val (value, _) = evaluate(first.substring(1))
                return (1 shl 25) or (encodeImmediate(value)
                    ?: throw IllegalArgumentException("#${hex(value)} can't be made by rotating 8 bits"))
            }
            return when (parts.size) {
                1 -> register(first)
                2 -> register(first) or shift(parts[1], allowRegister = true)
                else -> throw IllegalArgumentException("Too many operands: ${parts.joinToString(",")}")
            }
        }

        /** A shift such as `LSL #3`, `ASR R2` or `RRX`, as bits 4-11. */
        private fun shift(text: String, allowRegister: Boolean): Int {
            val upper = text.uppercase()
            if (upper == "RRX") return 3 shl 5
            val type = SHIFTS[upper.take(3)] ?: throw IllegalArgumentException("Not a shift: $text")
            val amount = text.substring(3).trim()
            if (!amount.startsWith('#')) {
                if (!allowRegister) throw IllegalArgumentException("Only a constant shift here, as in LSL #2")
                return (register(amount) shl 8) or (type shl 5) or 0x10
            }
            val (value, known) = evaluate(amount.substring(1))
            val n = if (known) value else 1
            val encoded = when (type) {
                0 -> n.takeIf { it in 0..31 }
                1, 2 -> n.takeIf { it in 1..32 }?.let { it and 31 }
                else -> n.takeIf { it in 1..31 }
            } ?: throw IllegalArgumentException("${text.take(3).uppercase()} #$n is out of range")
            return (encoded shl 7) or (type shl 5)
        }

        private fun transfer(decoded: Decoded, operand: String): Int {
            val load = decoded.mnemonic.code == 1
            val byte = if ('B' in decoded.suffix) 1 shl 22 else 0
            val translate = 'T' in decoded.suffix
            val comma = topLevelComma(operand) ?: throw IllegalArgumentException("${decoded.mnemonic.name} needs Rd, address")
            val rd = register(operand.substring(0, comma).trim()) shl 12
            val address = operand.substring(comma + 1).trim()
            val base = (if (load) 1 shl 20 else 0) or byte or rd or 0x04000000
            if (!address.startsWith('[')) {
                // An address: PC-relative.
                if (translate) throw IllegalArgumentException("T needs post-indexing, as in [Rn],#4")
                val (target, known) = evaluate(address)
                val offset = if (known) target - (pc + 8) else 0
                if (offset !in -4095..4095) throw IllegalArgumentException("${hex(target)} is out of range of PC (${hex(offset)})")
                return base or (1 shl 24) or (15 shl 16) or upAndOffset(offset)
            }
            val close = address.indexOf(']')
            if (close < 0) throw IllegalArgumentException("Missing ']'")
            val inside = splitTopLevel(address.substring(1, close))
            val after = address.substring(close + 1).trim()
            val rn = register(inside[0]) shl 16
            if (inside.size == 1 && (after.isEmpty() || after == "!") && !translate) {
                // [Rn] is [Rn,#0]; [Rn]! is the same with write-back.
                return base or (1 shl 24) or (1 shl 23) or rn or (if (after == "!") 1 shl 21 else 0)
            }
            if (inside.size == 1) {
                // Post-indexed: [Rn], offset. T is post-indexing with W set.
                if (!after.startsWith(',')) throw IllegalArgumentException("Unexpected '$after'")
                val offset = splitTopLevel(after.substring(1))
                return base or rn or (if (translate) 1 shl 21 else 0) or offset(offset)
            }
            if (translate) throw IllegalArgumentException("T needs post-indexing, as in [Rn],#4")
            val writeBack = when (after) {
                "" -> 0
                "!" -> 1 shl 21
                else -> throw IllegalArgumentException("Unexpected '$after'")
            }
            return base or (1 shl 24) or rn or writeBack or offset(inside.drop(1))
        }

        /** A transfer's offset: `#expression`, or `{+|-}Rm{,shift #n}`; with its U, I and offset bits. */
        private fun offset(parts: List<String>): Int {
            val first = parts[0]
            if (first.startsWith('#')) {
                if (parts.size > 1) throw IllegalArgumentException("Unexpected ${parts[1]} after an offset")
                val (value, _) = evaluate(first.substring(1))
                if (value !in -4095..4095) throw IllegalArgumentException("Offset ${hex(value)} is out of range (at most 4095)")
                return upAndOffset(value)
            }
            val negative = first.startsWith('-')
            val rm = register(first.removePrefix("-").removePrefix("+").trim())
            val shift = when (parts.size) {
                1 -> 0
                2 -> shift(parts[1], allowRegister = false)
                else -> throw IllegalArgumentException("Too many operands")
            }
            return (1 shl 25) or (if (negative) 0 else 1 shl 23) or shift or rm
        }

        private fun upAndOffset(offset: Int): Int = if (offset >= 0) (1 shl 23) or offset else -offset

        private fun block(decoded: Decoded, operand: String): Int {
            val load = decoded.mnemonic.code == 1
            val (pre, up) = (if (load) LOAD_MODES else STORE_MODES)[decoded.suffix]!!
            val comma = topLevelComma(operand) ?: throw IllegalArgumentException("${decoded.mnemonic.name} needs Rn, {registers}")
            var base = operand.substring(0, comma).trim()
            val writeBack = base.endsWith('!')
            if (writeBack) base = base.dropLast(1).trim()
            var list = operand.substring(comma + 1).trim()
            val hat = list.endsWith('^')
            if (hat) list = list.dropLast(1).trim()
            if (!list.startsWith('{') || !list.endsWith('}')) throw IllegalArgumentException("Registers go in braces, as in {R0-R3,PC}")
            var bits = 0
            for (item in list.substring(1, list.length - 1).split(',')) {
                val range = item.trim()
                if (range.isEmpty()) throw IllegalArgumentException("Missing a register in $list")
                val dash = range.indexOf('-')
                val (from, to) = if (dash < 0) register(range).let { it to it } else register(range.substring(0, dash)) to register(range.substring(dash + 1))
                if (to < from) throw IllegalArgumentException("Bad register range $range")
                for (r in from..to) bits = bits or (1 shl r)
            }
            if (bits == 0) throw IllegalArgumentException("No registers in $list")
            return 0x08000000 or (if (pre) 1 shl 24 else 0) or (if (up) 1 shl 23 else 0) or (if (hat) 1 shl 22 else 0) or
                (if (writeBack) 1 shl 21 else 0) or (if (load) 1 shl 20 else 0) or (register(base) shl 16) or bits
        }

        private fun register(text: String): Int {
            val name = text.trim().uppercase()
            REGISTER_NAMES[name]?.let { return it }
            val (value, known) = evaluate(text)
            if (known && value !in 0..15) throw IllegalArgumentException("Not a register: $text")
            return value and 15
        }

        /** A SWI's number: an expression, or a name in quotes, perhaps plus an expression: `"OS_WriteI"+ASC"A"`. */
        private fun swiNumber(operand: String): Int {
            val text = operand.trim()
            if (text.startsWith('"')) {
                val close = text.indexOf('"', 1)
                if (close < 0) throw IllegalArgumentException("Missing closing \"")
                val name = text.substring(1, close)
                val base = Swis.number(name) ?: throw IllegalArgumentException("SWI \"$name\" isn't one the devkit knows: use its number")
                val rest = text.substring(close + 1).trim()
                if (rest.isEmpty()) return base
                if (!rest.startsWith('+')) throw IllegalArgumentException("Unexpected '$rest' after the SWI name")
                return checkSwi(base + evaluate(rest.substring(1)).first)
            }
            // BASIC wants the name in quotes; without them, take it if it is a known SWI and not a label.
            Swis.number(text)?.takeIf { lookup(text) == null }?.let { return it }
            return checkSwi(evaluate(text).first)
        }

        private fun checkSwi(number: Int): Int {
            if (number !in 0..0xFFFFFF) throw IllegalArgumentException("SWI ${hex(number)} is out of range")
            return number
        }
    }

    private val ASSIGNMENT = Regex("""([A-Za-z_`][A-Za-z0-9_`]*%?)\s*=(?!=)(.*)""")
    private val SHIFTS = mapOf("LSL" to 0, "ASL" to 0, "LSR" to 1, "ASR" to 2, "ROR" to 3)
    private val REGISTER_NAMES: Map<String, Int> = buildMap {
        for (r in 0..15) put("R$r", r)
        put("PC", 15)
        put("LR", 14)
        put("SP", 13)
    }

    /** [value] as an 8-bit constant rotated right by an even amount, in bits 0-11; null if it can't be. */
    internal fun encodeImmediate(value: Int): Int? {
        for (rotate in 0 until 16) {
            val unrotated = value.rotateLeft(rotate * 2)
            if (unrotated and 0xFF.inv() == 0) return (rotate shl 8) or unrotated
        }
        return null
    }

    /** Where the first comma outside brackets, braces and strings is in [text]. */
    private fun topLevelComma(text: String): Int? {
        var depth = 0
        var inString = false
        for ((i, c) in text.withIndex()) {
            when {
                c == '"' -> inString = !inString
                inString -> {}
                c == '(' || c == '[' || c == '{' -> depth++
                c == ')' || c == ']' || c == '}' -> depth--
                c == ',' && depth == 0 -> return i
            }
        }
        return null
    }

    /** [text] split at each comma outside brackets, braces and strings, each part trimmed. */
    private fun splitTopLevel(text: String): List<String> {
        val parts = mutableListOf<String>()
        var rest = text
        while (true) {
            val comma = topLevelComma(rest) ?: break
            parts += rest.substring(0, comma).trim()
            rest = rest.substring(comma + 1)
        }
        parts += rest.trim()
        return parts
    }

    private fun hex(value: Int): String =
        if (value < 0) "-&" + (-value.toLong()).toString(16).uppercase() else "&" + value.toString(16).uppercase()
}

/** The operating system's SWI names, for `SWI "OS_WriteC"`: RISC OS 3.11's kernel's own list. */
object Swis {
    private val OS = listOf(
        "WriteC", "WriteS", "Write0", "NewLine", "ReadC", "CLI", "Byte", "Word", "File", "Args", "BGet", "BPut",
        "GBPB", "Find", "ReadLine", "Control", "GetEnv", "Exit", "SetEnv", "IntOn", "IntOff", "CallBack", "EnterOS",
        "BreakPt", "BreakCtrl", "UnusedSWI", "UpdateMEMC", "SetCallBack", "Mouse", "Heap", "Module", "Claim",
        "Release", "ReadUnsigned", "GenerateEvent", "ReadVarVal", "SetVarVal", "GSInit", "GSRead", "GSTrans",
        "BinaryToDecimal", "FSControl", "ChangeDynamicArea", "GenerateError", "ReadEscapeState",
        "EvaluateExpression", "SpriteOp", "ReadPalette", "ServiceCall", "ReadVduVariables", "ReadPoint", "UpCall",
        "CallAVector", "ReadModeVariable", "RemoveCursors", "RestoreCursors", "SWINumberToString",
        "SWINumberFromString", "ValidateAddress", "CallAfter", "CallEvery", "RemoveTickerEvent", "InstallKeyHandler",
        "CheckModeValid", "ChangeEnvironment", "ClaimScreenMemory", "ReadMonotonicTime", "SubstituteArgs",
        "PrettyPrint", "Plot", "WriteN", "AddToVector", "WriteEnv", "ReadArgs", "ReadRAMFsLimits",
        "ClaimDeviceVector", "ReleaseDeviceVector", "DelinkApplication", "RelinkApplication", "HeapSort",
        "ExitAndDie", "ReadMemMapInfo", "ReadMemMapEntries", "SetMemMapEntries", "AddCallBack", "ReadDefaultHandler",
        "SetECFOrigin", "SerialOp", "ReadSysInfo", "Confirm", "ChangedBox", "CRC", "ReadDynamicArea", "PrintChar",
        "ChangeRedirection", "RemoveCallBack", "FindMemMapEntries", "SetColour",
    )

    /** OS_WriteI: SWI &100 + the character, written `OS_WriteI` for &100. */
    const val WRITE_I = 0x100

    /** The X bit: errors come back with V set instead of being raised. */
    const val X_BIT = 0x20000

    /** The number of SWI [name], such as `OS_WriteC` or `XOS_Byte`; null if it isn't known. */
    fun number(name: String): Int? {
        val x = name.startsWith("X")
        val base = if (x) name.substring(1) else name
        if (!base.startsWith("OS_")) return null
        val number = when (val rest = base.substring(3)) {
            "WriteI" -> WRITE_I
            else -> OS.indexOf(rest).takeIf { it >= 0 } ?: return null
        }
        return if (x) number or X_BIT else number
    }

    /** The name of SWI [number], for the kernel's own; null for others. */
    fun name(number: Int): String? {
        val x = if (number and X_BIT != 0) "X" else ""
        val base = number and X_BIT.inv()
        return when {
            base in OS.indices -> "${x}OS_${OS[base]}"
            base in WRITE_I until WRITE_I + 0x100 -> "${x}OS_WriteI+${base - WRITE_I}"
            else -> null
        }
    }
}
