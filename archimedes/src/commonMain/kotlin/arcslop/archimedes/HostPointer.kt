// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.archimedes

/**
 * Puts the RISC OS pointer where the host's pointer is over the picture, so
 * the two move together exactly.
 *
 * Mouse movement from the keyboard is scaled by RISC OS's MouseStep, which
 * makes some pixels unreachable. Instead, [moveTo] writes the position
 * straight into the kernel's workspace, kept inside the kernel's mouse bounds
 * as its own movement is. The kernel draws the pointer there at the next
 * flyback. The workspace addresses are those of RISC OS 3.11. If what's there
 * doesn't look like RISC OS 3.11's workspace, nothing is written.
 */
object HostPointer {
    // The kernel's mouse position, in OS units, and its bounds.
    private const val MOUSE_X = 0x5B4
    private const val MOUSE_Y = 0x5B8
    private const val MOUSE_BOUND_LEFT = 0x5CC
    private const val MOUSE_BOUND_BOTTOM = 0x5D0
    private const val MOUSE_BOUND_RIGHT = 0x5D4
    private const val MOUSE_BOUND_TOP = 0x5D8

    // The screen mode's VDU variables.
    private const val X_WIND_LIMIT = 0x1080
    private const val Y_WIND_LIMIT = 0x1084
    private const val X_EIG_FACTOR = 0x1094
    private const val Y_EIG_FACTOR = 0x1098

    /**
     * Move the pointer to ([x], [y]) in the latest frame's pixels, as
     * [Vidc.pixels] has them; a point off the display area goes to its edge.
     * Returns false if the workspace doesn't look like RISC OS 3.11's, or the
     * machine isn't showing a picture yet.
     */
    fun moveTo(machine: ArcMachine, x: Double, y: Double): Boolean {
        val memc = machine.memc
        val vidc = machine.vidc
        val xLimit = memc.peekWord(X_WIND_LIMIT)
        val yLimit = memc.peekWord(Y_WIND_LIMIT)
        val xEig = memc.peekWord(X_EIG_FACTOR)
        val yEig = memc.peekWord(Y_EIG_FACTOR)
        val left = memc.peekWord(MOUSE_BOUND_LEFT)
        val bottom = memc.peekWord(MOUSE_BOUND_BOTTOM)
        val right = memc.peekWord(MOUSE_BOUND_RIGHT)
        val top = memc.peekWord(MOUSE_BOUND_TOP)
        val plausible = xLimit in 1..2047 && yLimit in 1..2047 && xEig in 0..3 && yEig in 0..3 &&
            left <= right && bottom <= top && left > -0x10000 && right < 0x10000 && bottom > -0x10000 && top < 0x10000
        if (!plausible || vidc.displayWidth <= 0 || vidc.displayHeight <= 0) return false

        val column = kotlin.math.floor((x - vidc.displayLeft) * (xLimit + 1) / vidc.displayWidth).toInt().coerceIn(0, xLimit)
        val row = kotlin.math.floor((y - vidc.displayTop) * (yLimit + 1) / vidc.displayHeight).toInt().coerceIn(0, yLimit)
        // OS units: y counts upwards from the bottom of the screen.
        memc.pokeWord(MOUSE_X, (column shl xEig).coerceIn(left, right))
        memc.pokeWord(MOUSE_Y, ((yLimit - row) shl yEig).coerceIn(bottom, top))
        return true
    }
}
