// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.archimedes

/**
 * Machine time in ticks of the 24 MHz crystal, from which the board derives
 * every other clock: the ARM2's 8 MHz (3 ticks), IOC's 2 MHz timer clock (12
 * ticks), VIDC's pixel clocks of 24, 16, 12 and 8 MHz, and its 1 MHz sound
 * clock (24 ticks).
 *
 * Chips that need to do something at a time to come ask for it with
 * [schedule]; the machine runs the CPU until the earliest such time and then
 * lets every chip catch up. Asking for a time does no harm if it is not the
 * earliest, so a chip asks again whenever its plans change.
 */
class ArcClock {
    var ticks: Long = 0
        internal set

    /** The earliest time some chip asked to be called; the machine updates the chips then. */
    var nextEvent: Long = Long.MAX_VALUE
        internal set

    fun schedule(time: Long) {
        if (time < nextEvent) nextEvent = time
    }

    companion object {
        const val TICKS_PER_SECOND = 24_000_000L
        const val TICKS_PER_CPU_CLOCK = 3
        const val TICKS_PER_MICROSECOND = 24
    }
}
