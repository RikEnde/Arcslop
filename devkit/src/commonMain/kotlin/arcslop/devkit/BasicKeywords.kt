// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.devkit

/**
 * BBC BASIC V's keywords (RISC OS 3.11, BASIC 1.05), in the order its
 * tokeniser tries them: the first that fits wins, so `ENDPROC` comes before
 * `END`, and an abbreviation such as `P.` means the first keyword starting
 * with P, `PRINT`. The order, tokens and flags are the ROM's own table, which
 * `BasicKeywordsTest` checks.
 *
 * BASIC V ran out of single-byte tokens, so some keywords take two bytes: a
 * prefix, then the token. [EXTENDED] marks them; the prefix is &C8 for
 * statements (with [STATEMENT]), &C6 for the functions SUM and BEAT (with
 * [FUNCTION]) and &C7 for commands.
 */
internal object BasicKeywords {
    class Keyword(val text: String, val token: Int, val flags: Int) {
        val isExtended: Boolean get() = flags and EXTENDED != 0

        /** The bytes stored for this keyword. */
        val bytes: List<Int> = when {
            !isExtended -> listOf(token)
            flags and STATEMENT != 0 -> listOf(0xC8, token)
            flags and FUNCTION != 0 -> listOf(0xC6, token)
            else -> listOf(0xC7, token)
        }

        fun has(flag: Int): Boolean = when {
            // In a two-byte keyword, these bits choose the prefix.
            isExtended && (flag == STATEMENT || flag == PSEUDO_VARIABLE || flag == START) -> false
            else -> flags and flag != 0
        }
    }

    /** Not tokenised when a letter, digit, `_` or `` ` `` follows, so `COUNTER` stays a name. */
    const val CONDITIONAL = 0x01

    /** What follows is the middle of a statement. */
    const val MIDDLE = 0x02

    /** What follows starts a statement, as after `THEN`. */
    const val START = 0x04

    /** In a two-byte keyword with [EXTENDED]: the &C6 prefix (the functions). */
    const val FUNCTION = 0x04

    /** A two-byte keyword. */
    const val EXTENDED = 0x08

    /** Numbers after it are line numbers, as after `GOTO`, and are encoded. */
    const val LINE_NUMBER = 0x10

    /** The rest of the line stays as it is, as after `REM`. */
    const val REST_OF_LINE = 0x20

    /** A pseudo-variable, such as `TIME`: at the start of a statement, where it is assigned to, the token is &40 higher. */
    const val PSEUDO_VARIABLE = 0x40

    /** In a two-byte keyword with [EXTENDED]: the &C8 prefix (the statements). */
    const val STATEMENT = 0x40

    /** The token of FN and PROC, after which a name follows that is never tokenised. */
    const val FN = 0xA4
    const val PROC = 0xF2

    /** ELSE, and the token it becomes when it starts a line (in a multi-line IF). */
    const val ELSE = 0x8B
    const val LINE_ELSE = 0xCC

    val all: List<Keyword> = listOf(
        k("AND", 0x80, 0x02), k("ABS", 0x94, 0x00), k("ACS", 0x95, 0x00), k("ADVAL", 0x96, 0x00), k("ASC", 0x97, 0x00),
        k("ASN", 0x98, 0x00), k("ATN", 0x99, 0x00), k("AUTO", 0x8F, 0x18), k("APPEND", 0x8E, 0x0A),
        k("BGET", 0x9A, 0x01), k("BPUT", 0xD5, 0x03), k("BEATS", 0x9E, 0x4A), k("BEAT", 0x8F, 0x0E),
        k("COLOUR", 0xFB, 0x02), k("CALL", 0xD6, 0x02), k("CASE", 0x8E, 0x4A), k("CHAIN", 0xD7, 0x02),
        k("CHR$", 0xBD, 0x00), k("CLEAR", 0xD8, 0x01), k("CLOSE", 0xD9, 0x03), k("CLG", 0xDA, 0x01),
        k("CLS", 0xDB, 0x01), k("COS", 0x9B, 0x00), k("COUNT", 0x9C, 0x01), k("CIRCLE", 0x8F, 0x4A),
        k("CRUNCH", 0x90, 0x0A), k("COLOR", 0xFB, 0x02), k("DATA", 0xDC, 0x20), k("DEG", 0x9D, 0x00),
        k("DEF", 0xDD, 0x00), k("DELETE", 0x91, 0x18), k("DIV", 0x81, 0x00), k("DIM", 0xDE, 0x02),
        k("DRAW", 0xDF, 0x02), k("ENDPROC", 0xE1, 0x01), k("EDIT", 0x92, 0x28), k("ENDWHILE", 0xCE, 0x01),
        k("ENDCASE", 0xCB, 0x01), k("ENDIF", 0xCD, 0x01), k("END", 0xE0, 0x01), k("ENVELOPE", 0xE2, 0x02),
        k("ELSE", 0x8B, 0x14), k("EVAL", 0xA0, 0x00), k("ERL", 0x9E, 0x01), k("ERROR", 0x85, 0x04),
        k("EOF", 0xC5, 0x01), k("EOR", 0x82, 0x02), k("ERR", 0x9F, 0x01), k("EXP", 0xA1, 0x00), k("EXT", 0xA2, 0x01),
        k("ELLIPSE", 0x9D, 0x4A), k("FOR", 0xE3, 0x02), k("FALSE", 0xA3, 0x01), k("FILL", 0x90, 0x4A),
        k("FN", 0xA4, 0x02), k("GOTO", 0xE5, 0x12), k("GET$", 0xBE, 0x00), k("GET", 0xA5, 0x00),
        k("GOSUB", 0xE4, 0x12), k("GCOL", 0xE6, 0x02), k("HIMEM", 0x93, 0x43), k("HELP", 0x93, 0x09),
        k("INPUT", 0xE8, 0x02), k("IF", 0xE7, 0x02), k("INKEY$", 0xBF, 0x00), k("INKEY", 0xA6, 0x00),
        k("INT", 0xA8, 0x00), k("INSTR(", 0xA7, 0x80), k("INSTALL", 0x9F, 0x0A), k("LIST", 0x94, 0x18),
        k("LINE", 0x86, 0x02), k("LOAD", 0x95, 0x0A), k("LOMEM", 0x92, 0x43), k("LOCAL", 0xEA, 0x02),
        k("LEFT$(", 0xC0, 0x80), k("LEN", 0xA9, 0x00), k("LET", 0xE9, 0x04), k("LOG", 0xAB, 0x00), k("LN", 0xAA, 0x00),
        k("LIBRARY", 0x9B, 0x4A), k("LVAR", 0x96, 0x09), k("MID$(", 0xC1, 0x80), k("MODE", 0xEB, 0x02),
        k("MOD", 0x83, 0x00), k("MOVE", 0xEC, 0x02), k("MOUSE", 0x97, 0x4A), k("NEXT", 0xED, 0x02),
        k("NEW", 0x97, 0x09), k("NOT", 0xAC, 0x00), k("OLD", 0x98, 0x09), k("ON", 0xEE, 0x02), k("OFF", 0x87, 0x00),
        k("OF", 0xCA, 0x00), k("ORIGIN", 0x91, 0x4A), k("OR", 0x84, 0x02), k("OPENIN", 0x8E, 0x00),
        k("OPENOUT", 0xAE, 0x00), k("OPENUP", 0xAD, 0x00), k("OSCLI", 0xFF, 0x02), k("OTHERWISE", 0x7F, 0x04),
        k("OVERLAY", 0xA3, 0x4A), k("PRINT", 0xF1, 0x02), k("PAGE", 0x90, 0x43), k("PTR", 0x8F, 0x43),
        k("PI", 0xAF, 0x01), k("PLOT", 0xF0, 0x02), k("POINT(", 0xB0, 0x80), k("POINT", 0x92, 0x4A),
        k("PROC", 0xF2, 0x02), k("POS", 0xB1, 0x01), k("QUIT", 0x98, 0x49), k("RETURN", 0xF8, 0x01),
        k("REPEAT", 0xF5, 0x00), k("REPORT", 0xF6, 0x01), k("READ", 0xF3, 0x02), k("REM", 0xF4, 0x20),
        k("RUN", 0xF9, 0x01), k("RAD", 0xB2, 0x00), k("RESTORE", 0xF7, 0x12), k("RIGHT$(", 0xC2, 0x80),
        k("RND", 0xB3, 0x01), k("RECTANGLE", 0x93, 0x4A), k("RENUMBER", 0x99, 0x18), k("STEP", 0x88, 0x00),
        k("SAVE", 0x9A, 0x0A), k("SGN", 0xB4, 0x00), k("SIN", 0xB5, 0x00), k("SQR", 0xB6, 0x00),
        k("SOUND", 0xD4, 0x02), k("SPC", 0x89, 0x00), k("STR$", 0xC3, 0x00), k("STRING$(", 0xC4, 0x80),
        k("STOP", 0xFA, 0x01), k("STEREO", 0xA2, 0x4A), k("SUM", 0x8E, 0x0E), k("SWAP", 0x94, 0x4A),
        k("SYS", 0x99, 0x4A), k("TAN", 0xB7, 0x00), k("TAB(", 0x8A, 0x80), k("TEMPO", 0x9F, 0x4A),
        k("TEXTLOAD", 0x9B, 0x0A), k("TEXTSAVE", 0x9C, 0x0A), k("THEN", 0x8C, 0x14), k("TIME", 0x91, 0x43),
        k("TINT", 0x9C, 0x4A), k("TO", 0xB8, 0x00), k("TRACE", 0xFC, 0x12), k("TRUE", 0xB9, 0x01),
        k("TWINO", 0x9E, 0x0A), k("TWIN", 0x9D, 0x09), k("UNTIL", 0xFD, 0x02), k("USR", 0xBA, 0x00),
        k("VDU", 0xEF, 0x02), k("VAL", 0xBB, 0x00), k("VPOS", 0xBC, 0x01), k("VOICES", 0xA0, 0x4A),
        k("VOICE", 0xA1, 0x4A), k("WHILE", 0x95, 0x4A), k("WHEN", 0xC9, 0x02), k("WAIT", 0x96, 0x49),
        k("WIDTH", 0xFE, 0x02),
    )

    private fun k(text: String, token: Int, flags: Int) = Keyword(text, token, flags)
}
