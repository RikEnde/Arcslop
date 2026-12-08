// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.archimedes

import arcslop.cpu.Arm2

/**
 * One ARM2 Archimedes: an 8 MHz ARM2 with MEMC, IOC and VIDC, [ramSize] bytes
 * of RAM (512 KiB on the A305, 1 MiB on the A310, up to 4 MiB on the A440/1),
 * the OS in [rom], the keyboard and mouse, the PCF8583 clock with its CMOS RAM
 * ([cmos], 256 bytes, or blank), and on the A4x0/1 machines the hard disc
 * controller ([hardDiscController]). UI, file loading and real-time pacing
 * live outside.
 *
 * Wiring, after MAME's `aa310.cpp`:
 * - IOC's IRQ and FIQ outputs drive the ARM's; VIDC's flyback is IOC's IR
 *   input, MEMC's sound interrupt its IL1.
 * - IOC control lines 0 and 1 are the I2C bus's data and clock.
 * - Peripheral bank 1 is the 1772 disc controller and bank 5 the latches;
 *   on the A4x0/1, bank 5 at speed 1 is the HD63463 hard disc controller,
 *   whose interrupt and data request are IOC's IL3 and IL4. The expansion
 *   card slots are empty.
 */
class ArcMachine(
    rom: ByteArray,
    val ramSize: Int = 0x100000,
    cmos: ByteArray? = null,
    hardDiscController: Boolean = false,
) {
    /** A machine of [model]: its RAM and hard disc controller. */
    constructor(rom: ByteArray, model: ArcModel, cmos: ByteArray? = null) :
        this(rom, model.ramSize, cmos, model.hardDiscController)

    val clock = ArcClock()
    val keyboard = Keyboard()
    val cmos = Pcf8583(cmos)
    val memc = Memc(ramSize, rom, clock)
    val ioc = Ioc(clock, keyboard, this.cmos)
    val vidc = Vidc(clock, memc, ioc)
    val cpu = Arm2(memc)
    val latches = Latches()
    val fdc = Wd1772(clock, ioc)
    val hdc: Hd63463? = if (hardDiscController) Hd63463(ioc) else null

    init {
        memc.ioc = ioc
        memc.vidc = vidc
        ioc.attach(1, fdc)
        ioc.attach(5, latches)
        hdc?.let { ioc.attach(5, it, speed = 1) }
        latches.onLatchA = { fdc.selectDrive(it) }
        latches.onLatchB = { fdc.controlLatch(it) }
        powerOn()
    }

    private fun powerOn() {
        memc.reset()
        ioc.reset()
        cpu.reset()
        update()
    }

    /**
     * Press reset: the ARM restarts and MEMC maps the ROM at 0 again. IOC keeps
     * its state, and its power-on bit stays clear, so RISC OS knows it isn't a
     * cold start.
     */
    fun reset() {
        memc.reset()
        cpu.reset()
    }

    /** Execute one CPU instruction or exception entry; return the elapsed ticks. */
    fun step(): Int {
        cpu.irqLine = ioc.irq
        cpu.fiqLine = ioc.fiq
        val ticks = cpu.step() * ArcClock.TICKS_PER_CPU_CLOCK
        clock.ticks += ticks
        if (clock.ticks >= clock.nextEvent) update()
        return ticks
    }

    /** Let every chip catch up with the clock, and find when they next need to. */
    fun update() {
        clock.nextEvent = Long.MAX_VALUE
        ioc.update()
        vidc.update()
        fdc.update()
    }

    /** The keyboard has something new to say: let IOC hear it. */
    fun keyboardChanged() = ioc.startReceiving()

    /** Run until at least [count] ticks have elapsed; stops at an instruction boundary. */
    fun runForTicks(count: Long) {
        val end = clock.ticks + count
        while (clock.ticks < end) step()
    }

    fun runForSeconds(seconds: Double) = runForTicks((seconds * ArcClock.TICKS_PER_SECOND).toLong())

    companion object {
        const val A305_RAM = 0x80000
        const val A310_RAM = 0x100000
    }
}

/**
 * The A3xx's two write-only latches on IOC bank 5. Latch A (`&40`) selects
 * the floppy drive (bits 0-3, active low), the side (bit 4, low for side 1),
 * the motor (bit 5) and IN USE (bit 6). Latch B (`&18`) holds the 1772's
 * density (bit 1) and reset (bit 3, low resets), and the printer strobe.
 * Reading the bank gives what MAME's A310 gives: 0 at the latches and IOEB, &0F
 * at the monitor type, &FF elsewhere.
 */
class Latches : IocPeripheral {
    var latchA = 0xFF
        private set
    var latchB = 0xFF
        private set
    var onLatchA: ((Int) -> Unit)? = null
    var onLatchB: ((Int) -> Unit)? = null

    override fun read(offset: Int): Int = when (offset and 0xFC) {
        0x18, 0x40, 0x50 -> 0
        0x70 -> 0x0F
        0x78 -> 0xFF
        else -> 0xFFFF
    }

    override fun write(offset: Int, value: Int) {
        when (offset and 0xFC) {
            0x40 -> {
                latchA = value and 0xFF
                onLatchA?.invoke(latchA)
            }
            0x18 -> {
                latchB = value and 0xFF
                onLatchB?.invoke(latchB)
            }
        }
    }
}
