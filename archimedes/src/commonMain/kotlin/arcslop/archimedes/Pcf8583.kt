// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.archimedes

/**
 * The PCF8583 clock and 256-byte RAM on IOC's I2C lines (control bits 0 and
 * 1). Bytes 0-15 are the clock: control, hundredths, seconds, minutes, hours,
 * year and date, weekday and month, in BCD. RISC OS keeps its configuration,
 * the "CMOS RAM", in bytes 16-255.
 *
 * The bus logic follows MAME's `pcf8583.cpp`: a start condition (SDA falling
 * while SCL is high) begins a transfer, the device answers at address `&A0`,
 * the first byte written sets the register pointer, and reading or writing
 * moves it on, wrapping within the 256 bytes.
 *
 * The clock doesn't run by itself: when a transfer starts, it is set from
 * [time], if there is one, so it reads the host's time.
 */
class Pcf8583(contents: ByteArray? = null) {
    private enum class State { IDLE, DEVICE_SELECT, REGISTER, DATA_IN, READ_SELECT_ACK, DATA_OUT }

    val data = ByteArray(256)
    private var state = State.IDLE
    private var scl = true
    private var sdaIn = true
    private var sdaOut = true
    private var bits = 0
    private var shift = 0
    private var pointer = 0

    /** Counts writes to the RAM, so a front end can tell when to save it. */
    var changes = 0L
        private set

    /** The time to read: year, month (1-12), day, weekday (0-6, Sunday first), hour, minute, second, hundredths. */
    var time: (() -> IntArray)? = null

    init {
        contents?.copyInto(data, 0, 0, minOf(256, contents.size))
    }

    /** SDA as the device drives it: low while acknowledging or sending a 0. */
    val sda: Boolean get() = sdaOut

    fun setLines(sda: Boolean, scl: Boolean) {
        // Clock first if it rises, data first if the clock falls, as a host bit-banging does.
        if (scl && !this.scl) {
            setSda(sda)
            setScl(true)
        } else {
            setScl(scl)
            setSda(sda)
        }
    }

    private fun setSda(level: Boolean) {
        if (level == sdaIn) return
        sdaIn = level
        if (!scl) return
        if (level) {
            state = State.IDLE // stop
        } else {
            state = State.DEVICE_SELECT // start
            bits = 0
            updateClock()
        }
        sdaOut = true
    }

    private fun setScl(level: Boolean) {
        if (level == scl) return
        scl = level
        when (state) {
            State.IDLE -> {}
            State.DEVICE_SELECT, State.REGISTER, State.DATA_IN -> receiveBit()
            State.READ_SELECT_ACK -> {
                bits = 0
                state = State.DATA_OUT
            }
            State.DATA_OUT -> sendBit()
        }
    }

    private fun receiveBit() {
        if (bits < 8) {
            if (scl) {
                shift = ((shift shl 1) or (if (sdaIn) 1 else 0)) and 0xFF
                bits++
            }
            return
        }
        if (scl) {
            bits++
            return
        }
        if (bits == 8) {
            when (state) {
                State.DEVICE_SELECT -> state = when {
                    shift and 0xFE != ADDRESS -> State.IDLE
                    shift and 1 == 0 -> State.REGISTER
                    else -> State.READ_SELECT_ACK
                }
                State.REGISTER -> {
                    pointer = shift
                    state = State.DATA_IN
                }
                else -> {
                    data[pointer] = shift.toByte()
                    if (pointer >= 0x10) changes++
                    pointer = (pointer + 1) and 0xFF
                }
            }
            // Acknowledge.
            if (state != State.IDLE) sdaOut = false
        } else {
            bits = 0
            sdaOut = true
        }
    }

    private fun sendBit() {
        if (bits < 8) {
            if (scl) {
                bits++
                return
            }
            if (bits == 0) {
                shift = data[pointer].toInt() and 0xFF
                pointer = (pointer + 1) and 0xFF
            }
            sdaOut = shift and 0x80 != 0
            shift = (shift shl 1) and 0xFF
            return
        }
        if (scl) {
            // The host's acknowledge: high means it wants no more.
            if (sdaIn) state = State.IDLE
            bits = 0
        } else {
            sdaOut = true
        }
    }

    private fun updateClock() {
        val now = time?.invoke() ?: return
        fun bcd(value: Int) = ((value / 10) shl 4) or (value % 10)
        data[1] = bcd(now[7]).toByte()
        data[2] = bcd(now[6]).toByte()
        data[3] = bcd(now[5]).toByte()
        data[4] = bcd(now[4]).toByte()
        data[5] = (((now[0] % 4) shl 6) or bcd(now[2])).toByte()
        data[6] = ((now[3] shl 5) or bcd(now[1])).toByte()
    }

    companion object {
        const val ADDRESS = 0xA0
    }
}
