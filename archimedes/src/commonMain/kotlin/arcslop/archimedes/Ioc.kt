// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.archimedes

/** A device on IOC's peripheral bus. [offset] is the address within its 64 KiB bank. */
interface IocPeripheral {
    fun read(offset: Int): Int
    fun write(offset: Int, value: Int)
}

/**
 * IOC, the I/O controller: interrupts, four timers, the keyboard's serial
 * link (KART), six general-purpose control lines, and the select and timing of
 * the peripherals on its bus.
 *
 * It answers at `&3000000-&33FFFFF` when address bit 21 is set. Bits 16-18
 * choose the bank: 0 is IOC's own registers, 1-7 the peripherals (on the
 * A3xx: 1 the 1772 disc controller, 2 Econet, 3 the serial port, 4 the
 * expansion cards, 5 the latches and printer). Bits 19-20 set the cycle speed,
 * which is not modelled, though a peripheral can answer at one speed only:
 * the A4x0/1's hard disc controller is bank 5 at speed 1 (`&32D0000`), where
 * the latches are at speed 2 (`&3350000`).
 *
 * IOC reads data from bits 16-23 of the data bus, which a byte store fills as
 * well as a word store, and returns it on bits 0-7 (16 bits for peripherals).
 *
 * | Offset | Read | Write |
 * |---|---|---|
 * | `&00` | Control lines | Control lines |
 * | `&04` | Keyboard receive | Keyboard send |
 * | `&10` `&14` `&18` | IRQ A status, request, mask | -, clear, mask |
 * | `&20` `&24` `&28` | IRQ B status, request, mask | -, -, mask |
 * | `&30` `&34` `&38` | FIQ status, request, mask | -, -, mask |
 * | `&40`... | Timer 0-3 count, low and high | Latch low and high, go, latch count |
 *
 * IRQ A: bit 7 always set, 6 timer 1, 5 timer 0, 4 power-on reset, 3 vertical
 * flyback (IR), 2 printer acknowledge (IF), 1-0 IL7-IL6. IRQ B: 7 keyboard
 * byte received, 6 keyboard ready to send, 5-0 IL5-IL0 (IL1 is MEMC's sound
 * interrupt; IL3 the hard disc controller's). FIQ: 7 always set, 6 IL0, 1 the 1772's
 * interrupt (FH1), 0 its data request (FH0).
 *
 * The timers count down at 2 MHz and reload from their latch as they pass
 * zero, so a latch of N gives N+1 counts; RISC OS's centisecond clock loads
 * 19999 into timer 0. Timers 0 and 1 interrupt. The keyboard link runs at
 * 31250 baud: a byte, with its start and two stop bits, takes 352 µs.
 *
 * This follows MAME's `acorn_ioc.cpp` and the IOC datasheet.
 */
class Ioc(private val clock: ArcClock, private val keyboard: Keyboard, private val cmos: Pcf8583) {
    /** By speed (address bits 19-20) and bank: `speed * 8 + bank`. */
    private val peripherals = arrayOfNulls<IocPeripheral>(32)

    private var irqStatusA = 0
    private var irqMaskA = 0
    private var irqStatusB = 0
    private var irqMaskB = 0
    private var fiqStatus = 0
    private var fiqMask = 0

    /** Control lines as last written; each is open-drain, so it reads 0 if anything pulls it low. */
    private var control = 0xFF

    /** Inputs on control lines 2-5: floppy ready (C2) and the unused ones. */
    var controlInputs = 0xFF

    private val timerInputLatch = IntArray(4)
    private val timerReload = IntArray(4)
    private val timerStart = LongArray(4)
    private val timerOutput = IntArray(4)
    private val timerNextFire = LongArray(4) { NEVER }

    // The keyboard link.
    private var kartReceived = 0
    private var transmitting = -1
    private var transmitDone = NEVER
    private var receiving = -1
    private var receiveDone = NEVER

    private var irLine = false
    private var ifLine = false

    /** The ARM's IRQ input. */
    var irq = false
        private set

    /** The ARM's FIQ input. */
    var fiq = false
        private set

    init {
        reset()
    }

    /** Puts [device] on [bank], at every cycle speed or only at [speed] (0-3). */
    fun attach(bank: Int, device: IocPeripheral?, speed: Int? = null) {
        require(bank in 1..7 && (speed == null || speed in 0..3))
        for (s in 0..3) if (speed == null || s == speed) peripherals[s * 8 + bank] = device
    }

    /** Power-on: the power-on reset bit is set, the masks clear, the timers stopped. */
    fun reset() {
        irqStatusA = FORCE or POWER_ON_RESET
        irqStatusB = KEYBOARD_TRANSMIT_EMPTY or (irqStatusB and 0x3F)
        fiqStatus = FORCE or (fiqStatus and 0x7F)
        irqMaskA = 0
        irqMaskB = 0
        fiqMask = 0
        control = 0xFF
        timerInputLatch.fill(0)
        timerReload.fill(0)
        timerStart.fill(clock.ticks)
        timerOutput.fill(0)
        timerNextFire.fill(NEVER)
        transmitting = -1
        transmitDone = NEVER
        receiving = -1
        receiveDone = NEVER
        cmos.setLines(sda = true, scl = true)
        update()
    }

    // ---------------------------------------------------------------- bus

    fun read(address: Int, byte: Boolean): Int {
        if (address and CHIP_SELECT == 0) return 0xFFFFFFFF.toInt()
        val bank = (address ushr 16) and 7
        if (bank == 0) return readRegister(address and 0x7C)
        return peripherals[peripheral(address)]?.read(address and 0xFFFF) ?: 0xFFFF
    }

    fun write(address: Int, value: Int) {
        if (address and CHIP_SELECT == 0) return
        val bank = (address ushr 16) and 7
        val data = (value ushr 16) and 0xFFFF
        if (bank == 0) writeRegister(address and 0x7C, data and 0xFF) else peripherals[peripheral(address)]?.write(address and 0xFFFF, data)
    }

    private fun peripheral(address: Int) = ((address ushr 19) and 3) * 8 + ((address ushr 16) and 7)

    /** A debugger's read: no side effects. */
    fun peek(offset: Int): Int = when (offset) {
        KART -> kartReceived
        else -> readRegisterQuietly(offset)
    }

    private fun readRegister(offset: Int): Int {
        if (offset == KART) {
            setStatusB(KEYBOARD_RECEIVE_FULL, false)
            return kartReceived
        }
        return readRegisterQuietly(offset)
    }

    private fun readRegisterQuietly(offset: Int): Int = when (offset) {
        CONTROL -> {
            val sda = if (cmos.sda) 1 else 0
            (control and controlInputs and (0x3E or sda) and 0x3F) or
                (if (ifLine) 0x40 else 0) or (if (irLine) 0x80 else 0)
        }
        KART -> kartReceived
        IRQ_STATUS_A -> irqStatusA
        IRQ_REQUEST_A -> irqStatusA and irqMaskA
        IRQ_MASK_A -> irqMaskA
        IRQ_STATUS_B -> irqStatusB
        IRQ_REQUEST_B -> irqStatusB and irqMaskB
        IRQ_MASK_B -> irqMaskB
        FIQ_STATUS -> fiqStatus
        FIQ_REQUEST -> fiqStatus and fiqMask
        FIQ_MASK -> fiqMask
        in TIMER_BASE until TIMER_BASE + 0x40 -> {
            val timer = (offset - TIMER_BASE) ushr 4
            when (offset and 0xC) {
                0x0 -> timerOutput[timer] and 0xFF
                0x4 -> (timerOutput[timer] ushr 8) and 0xFF
                else -> 0
            }
        }
        else -> 0
    }

    private fun writeRegister(offset: Int, value: Int) {
        when (offset) {
            CONTROL -> {
                control = value
                cmos.setLines(sda = value and 1 != 0, scl = value and 2 != 0)
            }
            KART -> {
                setStatusB(KEYBOARD_TRANSMIT_EMPTY, false)
                transmitting = value
                transmitDone = clock.ticks + BYTE_TICKS
                clock.schedule(transmitDone)
            }
            IRQ_REQUEST_A -> {
                irqStatusA = irqStatusA and (value and CLEARABLE_A).inv()
                update()
            }
            IRQ_MASK_A -> {
                irqMaskA = value
                update()
            }
            IRQ_MASK_B -> {
                irqMaskB = value
                update()
            }
            FIQ_MASK -> {
                fiqMask = value
                update()
            }
            in TIMER_BASE until TIMER_BASE + 0x40 -> {
                val timer = (offset - TIMER_BASE) ushr 4
                when (offset and 0xC) {
                    0x0 -> timerInputLatch[timer] = (timerInputLatch[timer] and 0xFF00) or value
                    0x4 -> timerInputLatch[timer] = (timerInputLatch[timer] and 0x00FF) or (value shl 8)
                    0x8 -> startTimer(timer)
                    else -> timerOutput[timer] = timerCount(timer)
                }
            }
        }
    }

    // ---------------------------------------------------------------- timers

    private fun startTimer(timer: Int) {
        timerReload[timer] = timerInputLatch[timer]
        timerStart[timer] = clock.ticks
        // A latch of 0 would interrupt at 2 MHz; nothing uses it, and MAME stops the timer.
        timerNextFire[timer] = if (timerReload[timer] == 0 || timer >= 2) NEVER else clock.ticks + timerPeriod(timer)
        if (timerNextFire[timer] != NEVER) clock.schedule(timerNextFire[timer])
    }

    private fun timerPeriod(timer: Int): Long = (timerReload[timer] + 1L) * TIMER_TICKS

    /** The count now: the latch counts down at 2 MHz and reloads as it passes 0. */
    private fun timerCount(timer: Int): Int {
        val counts = (clock.ticks - timerStart[timer]) / TIMER_TICKS
        val period = timerReload[timer] + 1L
        return (timerReload[timer] - counts % period).toInt()
    }

    // ---------------------------------------------------------------- events

    /** Catch up to the clock: timers, and the keyboard link. */
    fun update() {
        val now = clock.ticks
        for (timer in 0..1) {
            if (now >= timerNextFire[timer]) {
                val period = timerPeriod(timer)
                // Skip whole periods missed, as the hardware flag would just stay set.
                val missed = (now - timerNextFire[timer]) / period
                timerNextFire[timer] += (missed + 1) * period
                irqStatusA = irqStatusA or (if (timer == 0) TIMER_0 else TIMER_1)
            }
            if (timerNextFire[timer] != NEVER) clock.schedule(timerNextFire[timer])
        }
        if (now >= transmitDone) {
            transmitDone = NEVER
            irqStatusB = irqStatusB or KEYBOARD_TRANSMIT_EMPTY
            val byte = transmitting
            transmitting = -1
            keyboard.fromHost(byte)
        }
        if (now >= receiveDone) {
            receiveDone = NEVER
            kartReceived = receiving
            receiving = -1
            irqStatusB = irqStatusB or KEYBOARD_RECEIVE_FULL
        }
        startReceiving()
        if (transmitDone != NEVER) clock.schedule(transmitDone)
        if (receiveDone != NEVER) clock.schedule(receiveDone)
        updateLines()
    }

    /** Take the keyboard's next byte, if the line is free and it has one. */
    fun startReceiving() {
        if (receiving >= 0) return
        val byte = keyboard.nextByte() ?: return
        receiving = byte
        receiveDone = clock.ticks + BYTE_TICKS
        clock.schedule(receiveDone)
    }

    // ---------------------------------------------------------------- interrupt inputs

    /** VIDC's vertical flyback; IRQ A bit 3 is set as it rises. */
    fun setIr(on: Boolean) {
        if (on && !irLine) irqStatusA = irqStatusA or FLYBACK
        irLine = on
        updateLines()
    }

    /** MEMC's sound interrupt, on IL1. */
    fun setSoundInterrupt(on: Boolean) = setStatusB(SOUND, on)

    /** The hard disc controller's request, IL3: it has data to move, or a command has ended. */
    fun setHardDisc(on: Boolean) = setStatusB(HARD_DISC, on)

    /** The 1772's data request (FH0) and interrupt (FH1). */
    fun setFloppy(dataRequest: Boolean, interrupt: Boolean) {
        var status = fiqStatus and 0x03.inv()
        if (dataRequest) status = status or 0x01
        if (interrupt) status = status or 0x02
        fiqStatus = status
        updateLines()
    }

    private fun setStatusB(bit: Int, on: Boolean) {
        irqStatusB = if (on) irqStatusB or bit else irqStatusB and bit.inv()
        updateLines()
    }

    private fun updateLines() {
        irq = (irqStatusA and irqMaskA) != 0 || (irqStatusB and irqMaskB) != 0
        fiq = (fiqStatus and fiqMask) != 0
    }

    companion object {
        const val CHIP_SELECT = 1 shl 21
        const val CONTROL = 0x00
        const val KART = 0x04
        const val IRQ_STATUS_A = 0x10
        const val IRQ_REQUEST_A = 0x14
        const val IRQ_MASK_A = 0x18
        const val IRQ_STATUS_B = 0x20
        const val IRQ_REQUEST_B = 0x24
        const val IRQ_MASK_B = 0x28
        const val FIQ_STATUS = 0x30
        const val FIQ_REQUEST = 0x34
        const val FIQ_MASK = 0x38
        const val TIMER_BASE = 0x40

        const val FORCE = 0x80
        const val TIMER_1 = 0x40
        const val TIMER_0 = 0x20
        const val POWER_ON_RESET = 0x10
        const val FLYBACK = 0x08
        private const val CLEARABLE_A = 0x7C

        const val KEYBOARD_RECEIVE_FULL = 0x80
        const val KEYBOARD_TRANSMIT_EMPTY = 0x40
        const val SOUND = 0x02
        const val HARD_DISC = 0x08

        /** One timer count: 2 MHz. */
        const val TIMER_TICKS = 12L

        /** A keyboard byte: 11 bits at 31250 baud. */
        const val BYTE_TICKS = 11L * ArcClock.TICKS_PER_SECOND / 31250

        private const val NEVER = Long.MAX_VALUE
    }
}
