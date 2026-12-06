// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.archimedes

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KeyboardTest {
    private fun handshake(keyboard: Keyboard, ack: Int = Keyboard.SMAK): List<Int?> {
        keyboard.fromHost(Keyboard.HRST)
        val first = keyboard.nextByte()
        keyboard.fromHost(Keyboard.RAK1)
        val second = keyboard.nextByte()
        keyboard.fromHost(Keyboard.RAK2)
        val third = keyboard.nextByte()
        keyboard.fromHost(ack)
        return listOf(first, second, third)
    }

    @Test
    fun resetHandshakeEchoes() {
        val keyboard = Keyboard()
        assertEquals(listOf<Int?>(0xFF, 0xFE, 0xFD), handshake(keyboard))
        assertNull(keyboard.nextByte())
    }

    @Test
    fun outOfOrderResetStartsAgain() {
        val keyboard = Keyboard()
        keyboard.fromHost(Keyboard.HRST)
        keyboard.nextByte()
        keyboard.fromHost(Keyboard.RAK2)
        assertEquals(0xFF, keyboard.nextByte())
    }

    @Test
    fun keyPairsWaitForTheirAcknowledgements() {
        val keyboard = Keyboard()
        handshake(keyboard, Keyboard.NACK + 1) // SACK: keys only
        keyboard.press(ArcKey.A) // key &3C
        assertEquals(0xC3, keyboard.nextByte())
        assertNull(keyboard.nextByte()) // waits for BACK
        keyboard.fromHost(Keyboard.BACK)
        assertEquals(0xCC, keyboard.nextByte())
        keyboard.release(ArcKey.A)
        assertNull(keyboard.nextByte()) // waits for SACK
        keyboard.fromHost(Keyboard.NACK + 1)
        assertEquals(0xD3, keyboard.nextByte())
        keyboard.fromHost(Keyboard.BACK)
        assertEquals(0xDC, keyboard.nextByte())
    }

    @Test
    fun keysHeldThroughResetAreReported() {
        val keyboard = Keyboard()
        keyboard.press(ArcKey.DELETE)
        handshake(keyboard, Keyboard.NACK + 1)
        assertEquals(0xC3, keyboard.nextByte())
        keyboard.fromHost(Keyboard.BACK)
        assertEquals(0xC4, keyboard.nextByte())
    }

    @Test
    fun mouseMovesOnlyWhenEnabled() {
        val keyboard = Keyboard()
        handshake(keyboard, Keyboard.NACK + 1)
        keyboard.moveMouse(5, -3)
        assertNull(keyboard.nextByte())
        keyboard.fromHost(Keyboard.SMAK)
        assertEquals(5, keyboard.nextByte())
        keyboard.fromHost(Keyboard.BACK)
        assertEquals(0x7D, keyboard.nextByte()) // -3 in 7 bits
    }

    @Test
    fun identityAndLeds() {
        val keyboard = Keyboard()
        keyboard.fromHost(Keyboard.RQID)
        assertEquals(0x81, keyboard.nextByte())
        keyboard.fromHost(0x05)
        assertEquals(5, keyboard.leds)
    }
}

class IocTest {
    private val clock = ArcClock()
    private val keyboard = Keyboard()
    private val cmos = Pcf8583()
    private val ioc = Ioc(clock, keyboard, cmos)

    private fun write(offset: Int, value: Int) = ioc.write(0x3200000 + offset, value shl 16)
    private fun read(offset: Int) = ioc.read(0x3200000 + offset, byte = true)

    private fun advance(ticks: Long) {
        clock.ticks += ticks
        clock.nextEvent = Long.MAX_VALUE
        ioc.update()
    }

    @Test
    fun powerOnStatus() {
        assertEquals(0x90, read(Ioc.IRQ_STATUS_A))
        write(Ioc.IRQ_REQUEST_A, 0x10)
        assertEquals(0x80, read(Ioc.IRQ_STATUS_A))
    }

    @Test
    fun timerZeroInterruptsEveryLatchPlusOneCounts() {
        write(0x40, 0x1F) // 19999: 10 ms
        write(0x44, 0x4E)
        write(0x48, 0)
        write(Ioc.IRQ_MASK_A, Ioc.TIMER_0)
        advance(19999 * Ioc.TIMER_TICKS)
        assertFalse(ioc.irq)
        advance(Ioc.TIMER_TICKS)
        assertTrue(ioc.irq)
        write(Ioc.IRQ_REQUEST_A, Ioc.TIMER_0)
        assertFalse(ioc.irq)
    }

    @Test
    fun latchingTheCount() {
        write(0x50, 0x00)
        write(0x54, 0x10) // timer 1: &1000
        write(0x58, 0)
        advance(0x100 * Ioc.TIMER_TICKS)
        write(0x5C, 0)
        assertEquals(0x00, read(0x50))
        assertEquals(0x0F, read(0x54))
    }

    @Test
    fun keyboardBytesTakeTheirTime() {
        write(Ioc.KART, Keyboard.HRST)
        assertEquals(0, read(Ioc.IRQ_STATUS_B) and Ioc.KEYBOARD_TRANSMIT_EMPTY)
        advance(Ioc.BYTE_TICKS)
        assertEquals(Ioc.KEYBOARD_TRANSMIT_EMPTY, read(Ioc.IRQ_STATUS_B) and Ioc.KEYBOARD_TRANSMIT_EMPTY)
        assertEquals(0, read(Ioc.IRQ_STATUS_B) and Ioc.KEYBOARD_RECEIVE_FULL)
        advance(Ioc.BYTE_TICKS)
        assertEquals(Ioc.KEYBOARD_RECEIVE_FULL, read(Ioc.IRQ_STATUS_B) and Ioc.KEYBOARD_RECEIVE_FULL)
        assertEquals(0xFF, read(Ioc.KART))
        assertEquals(0, read(Ioc.IRQ_STATUS_B) and Ioc.KEYBOARD_RECEIVE_FULL)
    }

    @Test
    fun flybackInterruptsOnItsRisingEdge() {
        write(Ioc.IRQ_MASK_A, Ioc.FLYBACK)
        ioc.setIr(true)
        assertTrue(ioc.irq)
        assertEquals(0x80, read(Ioc.CONTROL) and 0x80)
        write(Ioc.IRQ_REQUEST_A, Ioc.FLYBACK)
        ioc.setIr(true)
        assertFalse(ioc.irq)
    }

    @Test
    fun fiqFromTheDiscController() {
        write(Ioc.FIQ_MASK, 0x01)
        ioc.setFloppy(dataRequest = true, interrupt = false)
        assertTrue(ioc.fiq)
        assertEquals(0x81, read(Ioc.FIQ_STATUS))
    }
}

class Pcf8583Test {
    private val chip = Pcf8583()

    private fun start() {
        chip.setLines(sda = true, scl = true)
        chip.setLines(sda = false, scl = true)
        chip.setLines(sda = false, scl = false)
    }

    private fun stop() {
        chip.setLines(sda = false, scl = false)
        chip.setLines(sda = false, scl = true)
        chip.setLines(sda = true, scl = true)
    }

    /** Send a byte; returns true if the chip acknowledged it. */
    private fun send(byte: Int): Boolean {
        for (bit in 7 downTo 0) {
            val level = (byte ushr bit) and 1 != 0
            chip.setLines(sda = level, scl = false)
            chip.setLines(sda = level, scl = true)
            chip.setLines(sda = level, scl = false)
        }
        chip.setLines(sda = true, scl = false)
        chip.setLines(sda = true, scl = true)
        val ack = !chip.sda
        chip.setLines(sda = true, scl = false)
        return ack
    }

    private fun receive(last: Boolean): Int {
        var value = 0
        for (bit in 0..7) {
            chip.setLines(sda = true, scl = true)
            value = (value shl 1) or (if (chip.sda) 1 else 0)
            chip.setLines(sda = true, scl = false)
        }
        chip.setLines(sda = last, scl = false)
        chip.setLines(sda = last, scl = true)
        chip.setLines(sda = last, scl = false)
        return value
    }

    @Test
    fun writeAndReadBackRam() {
        start()
        assertTrue(send(0xA0))
        assertTrue(send(0x40))
        assertTrue(send(0x12))
        assertTrue(send(0x34))
        stop()
        assertEquals(0x12, chip.data[0x40].toInt())
        assertEquals(0x34, chip.data[0x41].toInt())
        start()
        send(0xA0)
        send(0x40)
        start()
        assertTrue(send(0xA1))
        assertEquals(0x12, receive(last = false))
        assertEquals(0x34, receive(last = true))
        stop()
    }

    @Test
    fun otherAddressesAreIgnored() {
        start()
        assertFalse(send(0xA2))
        stop()
    }

    @Test
    fun theClockReadsTheTimeGiven() {
        chip.time = { intArrayOf(2026, 12, 6, 0, 15, 42, 7, 0) }
        start()
        send(0xA0)
        send(0x02)
        start()
        send(0xA1)
        assertEquals(0x07, receive(last = false)) // seconds, BCD
        assertEquals(0x42, receive(last = false))
        assertEquals(0x15, receive(last = false))
        assertEquals((2 shl 6) or 0x06, receive(last = false)) // year 2026 % 4, day
        assertEquals(0x12, receive(last = true)) // Sunday, December
        stop()
    }
}

class MemcTest {
    private val clock = ArcClock()
    private val rom = ByteArray(0x200000).also { it[0] = 0x11 }
    private val memc = Memc(0x400000, rom, clock)

    @Test
    fun romAppearsAtZeroUntilTheFirstHighAccess() {
        assertEquals(0x11, memc.readWord(0) and 0xFF)
        memc.readWord(0x3800000)
        assertFalse(memc.romAtZero)
        memc.readWord(0)
        assertTrue(memc.abort()) // nothing mapped yet
    }

    @Test
    fun pagesMapLogicalToPhysical() {
        memc.readWord(0x3800000)
        // 32 KiB pages (control bits 2-3 = 3), then logical page 1 to physical page 2, level 0.
        memc.writeWord(0x36E000C, 0)
        // Physical page 2 in 32K mode: bits 6-3 hold bits 4-0's low four, so 2 is bit 4.
        memc.writeWord(0x3800000 or (1 shl 15) or (2 shl 3), 0)
        memc.writeWord(0x2000000 + 2 * 0x8000 + 8, 0x12345678)
        assertEquals(0x12345678, memc.readWord(0x8008))
        assertFalse(memc.abort())
    }

    @Test
    fun userModeIsRefusedProtectedPagesAndIo() {
        memc.readWord(0x3800000)
        memc.writeWord(0x36E000C, 0)
        memc.writeWord(0x3800000 or (1 shl 15) or (2 shl 8), 0) // logical page 1, level 2
        memc.privileged = false
        memc.readWord(0x8000)
        assertTrue(memc.abort())
        memc.readWord(0x3200000)
        assertTrue(memc.abort())
        memc.readWord(0x3800000) // ROM is readable
        assertFalse(memc.abort())
    }

    @Test
    fun aPhysicalPageHasOneLogicalAddress() {
        memc.readWord(0x3800000)
        memc.writeWord(0x36E000C, 0)
        memc.writeWord(0x3800000 or (1 shl 15), 0) // logical 1 -> physical 0
        memc.writeWord(0x3800000 or (3 shl 15), 0) // logical 3 -> physical 0
        memc.readWord(0x8000)
        assertTrue(memc.abort())
        memc.readWord(0x18000)
        assertFalse(memc.abort())
    }
}

class FloppyDiscTest {
    @Test
    fun adfsEImagesRoundTrip() {
        val image = ByteArray(819200) { (it * 7).toByte() }
        val disc = FloppyDisc.fromImage(image)
        assertEquals(5, disc.sectors(1, 79).size)
        assertEquals(image[1024 * 5].toInt(), disc.sectors(1, 0)[0].data[0].toInt())
        assertTrue(image.contentEquals(disc.toImage()))
    }
}
