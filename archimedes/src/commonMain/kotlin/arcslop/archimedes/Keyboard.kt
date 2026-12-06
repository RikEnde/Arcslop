// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.archimedes

/**
 * The Archimedes keyboard, with the mouse plugged into it, as it talks to IOC
 * over the serial link.
 *
 * The real keyboard has its own microcontroller. Its ROM isn't available, so
 * this implements the protocol it speaks, from the *Archimedes 300 series
 * Technical Reference Manual* and RISC OS's keyboard driver:
 *
 * - Reset: the host sends HRST (`&FF`) and the keyboard answers HRST; then
 *   RAK1 (`&FE`) and RAK2 (`&FD`) are echoed in turn. Anything out of order
 *   makes the keyboard send HRST again. The host finishes with one of the
 *   acknowledgements below.
 * - The keyboard sends data in pairs of bytes. After the first the host
 *   answers BACK (`&3F`); after the second, NACK, SACK, MACK or SMAK
 *   (`&30`-`&33`), whose two low bits allow key scanning and mouse reports
 *   until the next acknowledgement.
 * - A key going down sends `&C0+row` then `&C0+column` of its key number;
 *   going up, `&D0+row` and `&D0+column`. The mouse buttons are keys `&70`-`&72`.
 * - Mouse movement is two bytes of 7-bit two's complement, X then Y (up is
 *   positive), sent when the mouse has moved and nothing else is waiting, or
 *   when the host asks with RQMP (`&22`).
 * - RQID (`&20`) gets `&81`, the UK keyboard's identity; `&00`-`&07` sets the
 *   CAPS, NUM and SCROLL LOCK lights; RQPD (`&4x`) is echoed as PDAT (`&Ex`).
 *
 * Keys held when the host resets the keyboard are reported once scanning is
 * allowed, which is how RISC OS sees keys held at power-on.
 */
class Keyboard {
    private enum class State { RESET_SENT, RAK1_SENT, RAK2_SENT, RUNNING }

    private var state = State.RESET_SENT
    private val output = ArrayDeque<Int>()
    private var keysEnabled = false
    private var mouseEnabled = false

    /** Second byte of a pair, waiting for BACK; then waiting for an acknowledgement. */
    private var pendingSecond = -1
    private var awaitingAck = false

    private val held = mutableSetOf<Int>()
    private val events = ArrayDeque<Int>()
    private var mouseX = 0
    private var mouseY = 0

    /** The lights, as last set: bit 0 CAPS LOCK, 1 NUM LOCK, 2 SCROLL LOCK. */
    var leds = 0
        private set

    /** Called for every byte the host sends. */
    var onLedsChanged: ((Int) -> Unit)? = null

    fun press(key: ArcKey) = press(key.code)

    fun release(key: ArcKey) = release(key.code)

    fun press(code: Int) {
        if (held.add(code)) events.addLast(code)
    }

    fun release(code: Int) {
        if (held.remove(code)) events.addLast(code or UP)
    }

    fun releaseAll() {
        for (code in held.toList()) release(code)
    }

    fun isHeld(key: ArcKey) = key.code in held

    /** Move the mouse by [dx], [dy] counts; y grows upwards, as RISC OS has it. */
    fun moveMouse(dx: Int, dy: Int) {
        mouseX += dx
        mouseY += dy
    }

    /** A byte from IOC. */
    fun fromHost(byte: Int) {
        when (byte) {
            HRST -> reset()
            RAK1 -> if (state == State.RESET_SENT) {
                output.addLast(RAK1)
                state = State.RAK1_SENT
            } else {
                reset()
            }
            RAK2 -> if (state == State.RAK1_SENT) {
                output.addLast(RAK2)
                state = State.RAK2_SENT
            } else {
                reset()
            }
            in NACK..SMAK -> {
                if (state == State.RAK2_SENT) state = State.RUNNING
                if (state == State.RUNNING) {
                    keysEnabled = byte and 1 != 0
                    mouseEnabled = byte and 2 != 0
                    awaitingAck = false
                }
            }
            BACK -> if (pendingSecond >= 0) {
                output.addLast(pendingSecond)
                pendingSecond = -1
                awaitingAck = true
            }
            RQID -> output.addLast(KBID or KEYBOARD_ID)
            RQMP -> if (state == State.RUNNING) sendMouse()
            in 0x00..0x07 -> {
                leds = byte
                onLedsChanged?.invoke(byte)
            }
            in RQPD..RQPD + 0xF -> output.addLast(PDAT or (byte and 0xF))
        }
    }

    /** The next byte to send to IOC, or null if there is nothing to send now. */
    fun nextByte(): Int? {
        if (output.isNotEmpty()) return output.removeFirst()
        if (state != State.RUNNING || awaitingAck || pendingSecond >= 0) return null
        if (keysEnabled && events.isNotEmpty()) {
            val event = events.removeFirst()
            val prefix = if (event and UP != 0) KUDA else KDDA
            val code = event and 0xFF
            pendingSecond = prefix or (code and 0xF)
            return prefix or (code ushr 4)
        }
        if (mouseEnabled && (mouseX != 0 || mouseY != 0)) {
            sendMouse()
            return output.removeFirst()
        }
        return null
    }

    private fun sendMouse() {
        val x = mouseX.coerceIn(-64, 63)
        val y = mouseY.coerceIn(-64, 63)
        mouseX -= x
        mouseY -= y
        output.addLast(x and 0x7F)
        pendingSecond = y and 0x7F
    }

    private fun reset() {
        output.clear()
        output.addLast(HRST)
        state = State.RESET_SENT
        keysEnabled = false
        mouseEnabled = false
        pendingSecond = -1
        awaitingAck = false
        // Keys still held are new to the host.
        events.clear()
        for (code in held.sorted()) events.addLast(code)
        mouseX = 0
        mouseY = 0
    }

    companion object {
        const val HRST = 0xFF
        const val RAK1 = 0xFE
        const val RAK2 = 0xFD
        const val RQPD = 0x40
        const val PDAT = 0xE0
        const val RQID = 0x20
        const val KBID = 0x80
        const val KDDA = 0xC0
        const val KUDA = 0xD0
        const val RQMP = 0x22
        const val BACK = 0x3F
        const val NACK = 0x30
        const val SMAK = 0x33
        const val KEYBOARD_ID = 0x01

        /** The CAPS LOCK light in [leds]. */
        const val CAPS_LED = 0x01
        private const val UP = 0x100
    }
}

/** The keys, with their key numbers (row in the high nibble, column in the low). */
enum class ArcKey(val code: Int, val label: String) {
    ESCAPE(0x00, "Escape"),
    F1(0x01, "F1"), F2(0x02, "F2"), F3(0x03, "F3"), F4(0x04, "F4"), F5(0x05, "F5"), F6(0x06, "F6"),
    F7(0x07, "F7"), F8(0x08, "F8"), F9(0x09, "F9"), F10(0x0A, "F10"), F11(0x0B, "F11"), F12(0x0C, "F12"),
    PRINT(0x0D, "Print"), SCROLL_LOCK(0x0E, "Scroll Lock"), BREAK(0x0F, "Break"),
    BACKTICK(0x10, "`"), KEY_1(0x11, "1"), KEY_2(0x12, "2"), KEY_3(0x13, "3"), KEY_4(0x14, "4"),
    KEY_5(0x15, "5"), KEY_6(0x16, "6"), KEY_7(0x17, "7"), KEY_8(0x18, "8"), KEY_9(0x19, "9"),
    KEY_0(0x1A, "0"), MINUS(0x1B, "-"), EQUALS(0x1C, "="), POUND(0x1D, "£"), BACKSPACE(0x1E, "Backspace"),
    INSERT(0x1F, "Insert"), HOME(0x20, "Home"), PAGE_UP(0x21, "Page Up"), NUM_LOCK(0x22, "Num Lock"),
    KEYPAD_SLASH(0x23, "Keypad /"), KEYPAD_STAR(0x24, "Keypad *"), KEYPAD_HASH(0x25, "Keypad #"),
    TAB(0x26, "Tab"), Q(0x27, "Q"), W(0x28, "W"), E(0x29, "E"), R(0x2A, "R"), T(0x2B, "T"), Y(0x2C, "Y"),
    U(0x2D, "U"), I(0x2E, "I"), O(0x2F, "O"), P(0x30, "P"), LEFT_BRACKET(0x31, "["), RIGHT_BRACKET(0x32, "]"),
    BACKSLASH(0x33, "\\"), DELETE(0x34, "Delete"), COPY(0x35, "Copy"), PAGE_DOWN(0x36, "Page Down"),
    KEYPAD_7(0x37, "Keypad 7"), KEYPAD_8(0x38, "Keypad 8"), KEYPAD_9(0x39, "Keypad 9"), KEYPAD_MINUS(0x3A, "Keypad -"),
    CTRL(0x3B, "Ctrl"), A(0x3C, "A"), S(0x3D, "S"), D(0x3E, "D"), F(0x3F, "F"), G(0x40, "G"), H(0x41, "H"),
    J(0x42, "J"), K(0x43, "K"), L(0x44, "L"), SEMICOLON(0x45, ";"), QUOTE(0x46, "'"), RETURN(0x47, "Return"),
    KEYPAD_4(0x48, "Keypad 4"), KEYPAD_5(0x49, "Keypad 5"), KEYPAD_6(0x4A, "Keypad 6"), KEYPAD_PLUS(0x4B, "Keypad +"),
    SHIFT(0x4C, "Shift"), Z(0x4E, "Z"), X(0x4F, "X"), C(0x50, "C"), V(0x51, "V"), B(0x52, "B"), N(0x53, "N"),
    M(0x54, "M"), COMMA(0x55, ","), PERIOD(0x56, "."), SLASH(0x57, "/"), RIGHT_SHIFT(0x58, "Right Shift"),
    UP(0x59, "Up"), KEYPAD_1(0x5A, "Keypad 1"), KEYPAD_2(0x5B, "Keypad 2"), KEYPAD_3(0x5C, "Keypad 3"),
    CAPS_LOCK(0x5D, "Caps Lock"), ALT(0x5E, "Alt"), SPACE(0x5F, "Space"), RIGHT_ALT(0x60, "Right Alt"),
    RIGHT_CTRL(0x61, "Right Ctrl"), LEFT(0x62, "Left"), DOWN(0x63, "Down"), RIGHT(0x64, "Right"),
    KEYPAD_0(0x65, "Keypad 0"), KEYPAD_POINT(0x66, "Keypad ."), ENTER(0x67, "Enter"),
    SELECT(0x70, "Select"), MENU(0x71, "Menu"), ADJUST(0x72, "Adjust"),
}
