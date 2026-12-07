// SPDX-FileCopyrightText: 2026 The Beebslop contributors
// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.archimedes

/**
 * Which key types each character on the UK keyboard RISC OS 3.11 uses, as
 * found by typing every key into BASIC: the symbols sit where they do on a US
 * keyboard (Shift+2 is `@`, Shift+' is `"`), with `£` on its own key.
 */
object KeyboardText {
    class Stroke(val key: ArcKey, val shift: Boolean)

    private val symbols: Map<Char, Stroke> = buildMap {
        val keys = listOf(
            ArcKey.BACKTICK to "`~", ArcKey.KEY_1 to "1!", ArcKey.KEY_2 to "2@", ArcKey.KEY_3 to "3#",
            ArcKey.KEY_4 to "4$", ArcKey.KEY_5 to "5%", ArcKey.KEY_6 to "6^", ArcKey.KEY_7 to "7&",
            ArcKey.KEY_8 to "8*", ArcKey.KEY_9 to "9(", ArcKey.KEY_0 to "0)", ArcKey.MINUS to "-_",
            ArcKey.EQUALS to "=+", ArcKey.LEFT_BRACKET to "[{", ArcKey.RIGHT_BRACKET to "]}",
            ArcKey.BACKSLASH to "\\|", ArcKey.SEMICOLON to ";:", ArcKey.QUOTE to "'\"", ArcKey.COMMA to ",<",
            ArcKey.PERIOD to ".>", ArcKey.SLASH to "/?", ArcKey.POUND to "£",
        )
        for ((key, chars) in keys) chars.forEachIndexed { shifted, c -> put(c, Stroke(key, shifted == 1)) }
        put(' ', Stroke(ArcKey.SPACE, false))
        put('\n', Stroke(ArcKey.RETURN, false))
    }

    /** The key for [char], with Caps Lock off; null if it can't be typed. */
    fun forCharacter(char: Char): Stroke? = when (char) {
        in 'a'..'z' -> Stroke(ArcKey.valueOf(char.uppercase()), false)
        in 'A'..'Z' -> Stroke(ArcKey.valueOf(char.toString()), true)
        else -> symbols[char]
    }

    fun canType(char: Char): Boolean = forCharacter(char) != null
}

/**
 * Presses keys over emulated time, like a steady typist: text for `--type`
 * and `--run`, or a key such as F12. Call [update] often (every frame will
 * do). Each key is held for [PRESS_TICKS], then released for [RELEASE_TICKS],
 * well inside the keyboard's auto-repeat delay; RETURN gets longer, so BASIC
 * or the command line can deal with the line first. Caps Lock is turned off
 * first if its LED is on, so the case comes out as written.
 */
class Typist {
    private sealed interface Item {
        class Text(val char: Char) : Item
        class Keys(val keys: List<ArcKey>, val holdTicks: Long) : Item
        class Wait(val ticks: Long) : Item
        class Action(val run: (ArcMachine) -> Unit) : Item
    }

    private val pending = ArrayDeque<Item>()
    private var held: List<ArcKey> = emptyList()
    private var heldReturn = false
    private var nextAt = 0L
    private var waitTicks = 0L

    val busy: Boolean get() = pending.isNotEmpty() || held.isNotEmpty()

    /** Queue [text], after [delayTicks] of quiet; returns the characters that can't be typed, which are skipped. */
    fun enqueue(text: String, delayTicks: Long = 0): Set<Char> {
        if (delayTicks > 0) pending += Item.Wait(delayTicks)
        val skipped = mutableSetOf<Char>()
        for (char in text.replace("\r\n", "\n").replace('\t', ' ')) {
            if (KeyboardText.canType(char)) pending += Item.Text(char) else skipped += char
        }
        return skipped
    }

    /** Press [keys] together, in order, for [holdTicks], after [delayTicks]. */
    fun enqueueKeys(keys: List<ArcKey>, holdTicks: Long = PRESS_TICKS, delayTicks: Long = 0) {
        require(keys.isNotEmpty())
        if (delayTicks > 0) pending += Item.Wait(delayTicks)
        pending += Item.Keys(keys, holdTicks)
    }

    /** Wait [ticks] before the next item. */
    fun enqueueWait(ticks: Long) {
        pending += Item.Wait(ticks)
    }

    /** Run [action] on the machine when the typing gets here. */
    fun enqueueAction(action: (ArcMachine) -> Unit) {
        pending += Item.Action(action)
    }

    fun cancel(machine: ArcMachine) {
        pending.clear()
        release(machine)
    }

    fun update(machine: ArcMachine) {
        val now = machine.clock.ticks
        if (now < nextAt) return
        if (held.isNotEmpty()) {
            val wasReturn = heldReturn
            release(machine)
            nextAt = now + if (wasReturn) RETURN_TICKS else RELEASE_TICKS
            return
        }
        when (val item = pending.removeFirstOrNull() ?: return) {
            is Item.Wait -> nextAt = now + item.ticks
            is Item.Action -> item.run(machine)
            is Item.Keys -> press(machine, item.keys, item.holdTicks)
            is Item.Text -> {
                if (machine.keyboard.leds and Keyboard.CAPS_LED != 0) {
                    pending.addFirst(item)
                    press(machine, listOf(ArcKey.CAPS_LOCK), PRESS_TICKS)
                    return
                }
                val stroke = KeyboardText.forCharacter(item.char) ?: return
                press(machine, listOfNotNull(ArcKey.SHIFT.takeIf { stroke.shift }, stroke.key), PRESS_TICKS)
            }
        }
    }

    private fun press(machine: ArcMachine, keys: List<ArcKey>, holdTicks: Long) {
        keys.forEach(machine.keyboard::press)
        machine.keyboardChanged()
        held = keys
        heldReturn = ArcKey.RETURN in keys
        nextAt = machine.clock.ticks + holdTicks
    }

    private fun release(machine: ArcMachine) {
        if (held.isEmpty()) return
        held.reversed().forEach(machine.keyboard::release)
        machine.keyboardChanged()
        held = emptyList()
        heldReturn = false
    }

    companion object {
        const val PRESS_TICKS = 40L * ArcClock.TICKS_PER_SECOND / 1000
        const val RELEASE_TICKS = 40L * ArcClock.TICKS_PER_SECOND / 1000
        const val RETURN_TICKS = 150L * ArcClock.TICKS_PER_SECOND / 1000
    }
}
