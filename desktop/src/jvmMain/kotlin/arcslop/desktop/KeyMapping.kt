// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.desktop

import arcslop.archimedes.ArcKey
import java.awt.event.KeyEvent

/**
 * Host keys to Archimedes keys by position: the Archimedes keyboard is laid
 * out much like a PC's, so most keys map to the key in the same place. End is
 * COPY, Pause is BREAK, and on a Mac, Option is ALT (Cmd stays with the menus).
 */
object KeyMapping {
    fun map(event: KeyEvent): ArcKey? {
        val numpad = event.keyLocation == KeyEvent.KEY_LOCATION_NUMPAD
        val right = event.keyLocation == KeyEvent.KEY_LOCATION_RIGHT
        return when (event.keyCode) {
            KeyEvent.VK_ENTER -> if (numpad) ArcKey.ENTER else ArcKey.RETURN
            KeyEvent.VK_SHIFT -> if (right) ArcKey.RIGHT_SHIFT else ArcKey.SHIFT
            KeyEvent.VK_CONTROL -> if (right) ArcKey.RIGHT_CTRL else ArcKey.CTRL
            KeyEvent.VK_ALT, KeyEvent.VK_ALT_GRAPH -> if (right || event.keyCode == KeyEvent.VK_ALT_GRAPH) ArcKey.RIGHT_ALT else ArcKey.ALT
            else -> KEYS[event.keyCode]
        }
    }

    private val KEYS: Map<Int, ArcKey> = buildMap {
        put(KeyEvent.VK_ESCAPE, ArcKey.ESCAPE)
        val functionKeys = listOf(
            KeyEvent.VK_F1, KeyEvent.VK_F2, KeyEvent.VK_F3, KeyEvent.VK_F4, KeyEvent.VK_F5, KeyEvent.VK_F6,
            KeyEvent.VK_F7, KeyEvent.VK_F8, KeyEvent.VK_F9, KeyEvent.VK_F10, KeyEvent.VK_F11, KeyEvent.VK_F12,
        )
        val arcFunctionKeys = listOf(
            ArcKey.F1, ArcKey.F2, ArcKey.F3, ArcKey.F4, ArcKey.F5, ArcKey.F6,
            ArcKey.F7, ArcKey.F8, ArcKey.F9, ArcKey.F10, ArcKey.F11, ArcKey.F12,
        )
        for (i in functionKeys.indices) put(functionKeys[i], arcFunctionKeys[i])
        put(KeyEvent.VK_PRINTSCREEN, ArcKey.PRINT)
        put(KeyEvent.VK_SCROLL_LOCK, ArcKey.SCROLL_LOCK)
        put(KeyEvent.VK_PAUSE, ArcKey.BREAK)
        put(KeyEvent.VK_BACK_QUOTE, ArcKey.BACKTICK)
        val digits = listOf(ArcKey.KEY_0, ArcKey.KEY_1, ArcKey.KEY_2, ArcKey.KEY_3, ArcKey.KEY_4,
            ArcKey.KEY_5, ArcKey.KEY_6, ArcKey.KEY_7, ArcKey.KEY_8, ArcKey.KEY_9)
        for (i in 0..9) put(KeyEvent.VK_0 + i, digits[i])
        put(KeyEvent.VK_MINUS, ArcKey.MINUS)
        put(KeyEvent.VK_EQUALS, ArcKey.EQUALS)
        put(KeyEvent.VK_BACK_SPACE, ArcKey.BACKSPACE)
        put(KeyEvent.VK_INSERT, ArcKey.INSERT)
        put(KeyEvent.VK_HOME, ArcKey.HOME)
        put(KeyEvent.VK_PAGE_UP, ArcKey.PAGE_UP)
        put(KeyEvent.VK_NUM_LOCK, ArcKey.NUM_LOCK)
        put(KeyEvent.VK_DIVIDE, ArcKey.KEYPAD_SLASH)
        put(KeyEvent.VK_MULTIPLY, ArcKey.KEYPAD_STAR)
        put(KeyEvent.VK_TAB, ArcKey.TAB)
        for (c in 'A'..'Z') put(KeyEvent.VK_A + (c - 'A'), ArcKey.valueOf(c.toString()))
        put(KeyEvent.VK_OPEN_BRACKET, ArcKey.LEFT_BRACKET)
        put(KeyEvent.VK_CLOSE_BRACKET, ArcKey.RIGHT_BRACKET)
        put(KeyEvent.VK_BACK_SLASH, ArcKey.BACKSLASH)
        put(KeyEvent.VK_DELETE, ArcKey.DELETE)
        put(KeyEvent.VK_END, ArcKey.COPY)
        put(KeyEvent.VK_PAGE_DOWN, ArcKey.PAGE_DOWN)
        put(KeyEvent.VK_NUMPAD7, ArcKey.KEYPAD_7)
        put(KeyEvent.VK_NUMPAD8, ArcKey.KEYPAD_8)
        put(KeyEvent.VK_NUMPAD9, ArcKey.KEYPAD_9)
        put(KeyEvent.VK_SUBTRACT, ArcKey.KEYPAD_MINUS)
        put(KeyEvent.VK_SEMICOLON, ArcKey.SEMICOLON)
        put(KeyEvent.VK_QUOTE, ArcKey.QUOTE)
        put(KeyEvent.VK_NUMPAD4, ArcKey.KEYPAD_4)
        put(KeyEvent.VK_NUMPAD5, ArcKey.KEYPAD_5)
        put(KeyEvent.VK_NUMPAD6, ArcKey.KEYPAD_6)
        put(KeyEvent.VK_ADD, ArcKey.KEYPAD_PLUS)
        put(KeyEvent.VK_COMMA, ArcKey.COMMA)
        put(KeyEvent.VK_PERIOD, ArcKey.PERIOD)
        put(KeyEvent.VK_SLASH, ArcKey.SLASH)
        put(KeyEvent.VK_UP, ArcKey.UP)
        put(KeyEvent.VK_NUMPAD1, ArcKey.KEYPAD_1)
        put(KeyEvent.VK_NUMPAD2, ArcKey.KEYPAD_2)
        put(KeyEvent.VK_NUMPAD3, ArcKey.KEYPAD_3)
        put(KeyEvent.VK_CAPS_LOCK, ArcKey.CAPS_LOCK)
        put(KeyEvent.VK_SPACE, ArcKey.SPACE)
        put(KeyEvent.VK_LEFT, ArcKey.LEFT)
        put(KeyEvent.VK_DOWN, ArcKey.DOWN)
        put(KeyEvent.VK_RIGHT, ArcKey.RIGHT)
        put(KeyEvent.VK_NUMPAD0, ArcKey.KEYPAD_0)
        put(KeyEvent.VK_DECIMAL, ArcKey.KEYPAD_POINT)
        put(KeyEvent.VK_NUMBER_SIGN, ArcKey.KEYPAD_HASH)
    }
}
