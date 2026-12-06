// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.archimedes

/**
 * The WD1772 floppy disc controller on IOC bank 1, with up to four drives.
 *
 * Registers, a word apart: status and command at 0, track at 4, sector at 8,
 * data at `&C`. The controller's data request is IOC's FH0 and its interrupt
 * FH1, which RISC OS's ADFS takes as FIQs and moves the data in its FIQ
 * handler. Latch A selects the drive and side; latch B can hold the
 * controller in reset.
 *
 * The disc is modelled sector by sector, not as flux. It turns at 300 rpm,
 * a byte passes the head every 32 µs (double density), sectors lie evenly
 * around their track, and a command finds its sector when it comes round.
 * Steps take 6, 12, 20 or 30 ms as the command's rate bits say. Commands that
 * start the motor wait six turns for it to spin up unless told not to, and the
 * motor stops after ten idle turns. A sector that isn't there is reported after
 * five turns. A byte the CPU doesn't take or give within its 32 µs is lost:
 * reading carries on, writing stops.
 *
 * Write Track takes the whole track from the CPU, as the format program builds
 * it: `&F5` writes a sync byte, `&F7` the CRC, `&FE` an ID field and `&FB` a
 * data field. The sectors it finds replace the track's.
 *
 * Commands and status bits are from the WD177x datasheet; MAME's `wd_fdc.cpp`
 * was consulted for the order of events.
 */
class Wd1772(private val clock: ArcClock, private val ioc: Ioc) : IocPeripheral {
    val drives = arrayOfNulls<FloppyDisc>(4)
    private val headTrack = IntArray(4)
    private var selected = -1
    private var side = 0

    private var trackRegister = 0
    private var sectorRegister = 0
    private var dataRegister = 0
    private var command = 0
    private var direction = 1

    private var busy = false
    private var typeOne = true
    private var flags = 0
    private var dataRequest = false
    private var interrupt = false
    var motorOn = false
        private set
    private var spunUp = false
    private var motorOffTime = NEVER

    private var eventTime = NEVER
    private var action: (() -> Unit)? = null

    // A transfer under way.
    private var sector: FloppyDisc.Sector? = null
    private var bytes = ByteArray(0)
    private var position = 0
    private val formatted = ArrayList<Byte>()

    private val disc: FloppyDisc? get() = if (selected >= 0) drives[selected] else null

    override fun read(offset: Int): Int = when ((offset ushr 2) and 3) {
        0 -> {
            setInterrupt(false)
            status()
        }
        1 -> trackRegister
        2 -> sectorRegister
        else -> {
            setDataRequest(false)
            dataRegister
        }
    }

    /** A debugger's read: no side effects. */
    fun peek(offset: Int): Int = when ((offset ushr 2) and 3) {
        0 -> status()
        1 -> trackRegister
        2 -> sectorRegister
        else -> dataRegister
    }

    override fun write(offset: Int, value: Int) {
        val byte = value and 0xFF
        when ((offset ushr 2) and 3) {
            0 -> command(byte)
            1 -> if (!busy) trackRegister = byte
            2 -> if (!busy) sectorRegister = byte
            else -> {
                dataRegister = byte
                setDataRequest(false)
            }
        }
    }

    /** Latch A: drive select (bits 0-3, active low) and side (bit 4, low for side 1). */
    fun selectDrive(latch: Int) {
        selected = (0..3).firstOrNull { latch and (1 shl it) == 0 } ?: -1
        side = if (latch and 0x10 == 0) 1 else 0
    }

    /** Latch B: bit 3 low holds the controller in reset. */
    fun controlLatch(latch: Int) {
        if (latch and 0x08 == 0) reset()
    }

    fun reset() {
        busy = false
        typeOne = true
        flags = 0
        action = null
        eventTime = NEVER
        trackRegister = 0
        sectorRegister = 1
        setDataRequest(false)
        setInterrupt(false)
    }

    private fun status(): Int {
        var value = flags
        if (motorOn) value = value or 0x80
        if (busy) value = value or 0x01
        if (typeOne) {
            if (disc?.writeProtected == true) value = value or 0x40
            if (spunUp) value = value or 0x20
            if (selected >= 0 && headTrack[selected] == 0) value = value or 0x04
            if (indexPulse()) value = value or 0x02
        } else if (dataRequest) {
            value = value or 0x02
        }
        return value
    }

    private fun indexPulse(): Boolean = disc != null && motorOn && clock.ticks % REVOLUTION < REVOLUTION / 50

    // ---------------------------------------------------------------- commands

    private fun command(value: Int) {
        if (value and 0xF0 == 0xD0) {
            forceInterrupt(value)
            return
        }
        if (busy) return
        command = value
        setInterrupt(false)
        setDataRequest(false)
        busy = true
        flags = 0
        typeOne = value < 0x80
        val spinUp = !motorOn && value and 0x08 == 0
        motorOn = true
        motorOffTime = NEVER
        if (spinUp) {
            spunUp = false
            after(6 * REVOLUTION) {
                spunUp = true
                begin()
            }
        } else {
            after(BYTE_TICKS) { begin() }
        }
    }

    private fun begin() {
        when (command ushr 4) {
            0x0 -> stepTo(0, restore = true)
            0x1 -> stepTo(dataRegister, restore = false)
            0x2, 0x3 -> step(direction)
            0x4, 0x5 -> step(1)
            0x6, 0x7 -> step(-1)
            0x8, 0x9 -> settleThen { findSector { readSector() } }
            0xA, 0xB -> if (disc?.writeProtected == true) {
                flags = flags or WRITE_PROTECT
                finish()
            } else {
                settleThen { findSector { writeSector() } }
            }
            0xC -> settleThen { readAddress() }
            0xE -> settleThen { finish() } // Read Track: not modelled
            else -> if (disc?.writeProtected == true) {
                flags = flags or WRITE_PROTECT
                finish()
            } else {
                settleThen { writeTrack() }
            }
        }
    }

    private fun stepRate(): Long = STEP_MS[command and 3] * TICKS_PER_MS

    private fun stepTo(target: Int, restore: Boolean) {
        val drive = selected
        val from = if (restore) 255 else trackRegister
        val steps = if (restore) (if (drive >= 0) headTrack[drive] else 0) else kotlin.math.abs(target - from)
        if (target != from) direction = if (target > from) 1 else -1
        if (drive >= 0) {
            headTrack[drive] = if (restore) 0 else (headTrack[drive] + (target - from)).coerceIn(0, 83)
        }
        trackRegister = target
        after(steps * stepRate() + 1) { verifyThen() }
    }

    private fun step(towards: Int) {
        direction = towards
        val drive = selected
        if (drive >= 0) headTrack[drive] = (headTrack[drive] + towards).coerceIn(0, 83)
        if (command and 0x10 != 0) trackRegister = (trackRegister + towards) and 0xFF
        after(stepRate()) { verifyThen() }
    }

    /** With the verify bit, check an ID field on this track carries the track register's number. */
    private fun verifyThen() {
        if (command and 0x04 == 0) {
            finish()
            return
        }
        after(SETTLE) {
            val drive = selected
            val match = if (drive >= 0) disc?.sectors(side, headTrack[drive])?.firstOrNull { it.track == trackRegister } else null
            if (match == null) {
                after(5 * REVOLUTION) {
                    flags = flags or RECORD_NOT_FOUND
                    finish()
                }
            } else {
                after(untilSector(match)) { finish() }
            }
        }
    }

    private fun settleThen(next: () -> Unit) {
        if (command and 0x04 != 0) after(SETTLE) { next() } else next()
    }

    private fun currentTrack(): List<FloppyDisc.Sector> {
        val drive = selected
        if (drive < 0) return emptyList()
        return disc?.sectors(side, headTrack[drive]) ?: emptyList()
    }

    /** Ticks until [target]'s ID field next passes the head. */
    private fun untilSector(target: FloppyDisc.Sector): Long {
        val track = currentTrack()
        val index = track.indexOf(target).coerceAtLeast(0)
        val position = REVOLUTION * index / maxOf(track.size, 1) + REVOLUTION / 100
        val now = clock.ticks % REVOLUTION
        return ((position - now) % REVOLUTION + REVOLUTION) % REVOLUTION + 1
    }

    private fun findSector(then: () -> Unit) {
        val found = currentTrack().firstOrNull { it.track == trackRegister && it.number == sectorRegister }
        if (found == null) {
            after(5 * REVOLUTION) {
                flags = flags or RECORD_NOT_FOUND
                finish()
            }
            return
        }
        sector = found
        after(untilSector(found)) { then() }
    }

    private fun readSector() {
        bytes = sector!!.data
        position = 0
        after(ID_TO_DATA) { readByte() }
    }

    private fun readByte() {
        if (position < bytes.size) {
            if (dataRequest) flags = flags or LOST_DATA
            dataRegister = bytes[position++].toInt() and 0xFF
            setDataRequest(true)
            after(BYTE_TICKS) { readByte() }
            return
        }
        // The CRC, then on to the next sector for a multiple-sector read.
        after(2 * BYTE_TICKS) {
            if (command and 0x10 != 0) {
                sectorRegister = (sectorRegister + 1) and 0xFF
                findSector { readSector() }
            } else {
                finish()
            }
        }
    }

    private fun writeSector() {
        val target = sector!!
        position = 0
        setDataRequest(true)
        // The first byte must come within the gap before the data field.
        after(ID_TO_DATA) {
            if (dataRequest) {
                flags = flags or LOST_DATA
                finish()
                return@after
            }
            writeByte(target)
        }
    }

    private fun writeByte(target: FloppyDisc.Sector) {
        if (position > 0 && dataRequest) {
            flags = flags or LOST_DATA
            dataRegister = 0
        }
        target.data[position++] = dataRegister.toByte()
        if (position < target.data.size) {
            setDataRequest(true)
            after(BYTE_TICKS) { writeByte(target) }
        } else {
            disc?.changed()
            after(2 * BYTE_TICKS) {
                if (command and 0x10 != 0) {
                    sectorRegister = (sectorRegister + 1) and 0xFF
                    findSector { writeSector() }
                } else {
                    finish()
                }
            }
        }
    }

    private fun readAddress() {
        val track = currentTrack()
        if (track.isEmpty()) {
            after(5 * REVOLUTION) {
                flags = flags or RECORD_NOT_FOUND
                finish()
            }
            return
        }
        // The next ID field round.
        val next = track.minBy { untilSector(it) }
        after(untilSector(next)) {
            bytes = byteArrayOf(next.track.toByte(), next.side.toByte(), next.number.toByte(), next.sizeCode.toByte(), 0, 0)
            position = 0
            sectorRegister = next.track
            readIdByte()
        }
    }

    private fun readIdByte() {
        if (position < bytes.size) {
            if (dataRequest) flags = flags or LOST_DATA
            dataRegister = bytes[position++].toInt() and 0xFF
            setDataRequest(true)
            after(BYTE_TICKS) { readIdByte() }
        } else {
            finish()
        }
    }

    private fun writeTrack() {
        formatted.clear()
        setDataRequest(true)
        // Writing starts at the index hole and runs for one turn.
        val untilIndex = (REVOLUTION - clock.ticks % REVOLUTION) % REVOLUTION + 1
        after(untilIndex) {
            if (dataRequest) {
                flags = flags or LOST_DATA
                finish()
                return@after
            }
            position = 0
            formatByte()
        }
    }

    private fun formatByte() {
        if (position > 0 && dataRequest) flags = flags or LOST_DATA
        formatted.add(if (dataRequest && position > 0) 0x4E.toByte() else dataRegister.toByte())
        position++
        if (position < BYTES_PER_TRACK) {
            setDataRequest(true)
            after(BYTE_TICKS) { formatByte() }
        } else {
            setDataRequest(false)
            val drive = selected
            if (drive >= 0) disc?.replaceTrack(side, headTrack[drive], parseTrack(formatted))
            finish()
        }
    }

    /** The sectors in a track as Write Track was given it. */
    private fun parseTrack(stream: List<Byte>): List<FloppyDisc.Sector> {
        val sectors = mutableListOf<FloppyDisc.Sector>()
        var i = 0
        var id: IntArray? = null
        while (i < stream.size) {
            val b = stream[i].toInt() and 0xFF
            val afterSync = i > 0 && (stream[i - 1].toInt() and 0xFF) == 0xF5
            if (afterSync && b == 0xFE && i + 4 < stream.size) {
                id = IntArray(4) { stream[i + 1 + it].toInt() and 0xFF }
                i += 5
                continue
            }
            if (afterSync && b == 0xFB && id != null) {
                val size = 128 shl (id[3] and 3)
                val data = ByteArray(size) { stream.getOrElse(i + 1 + it) { 0 } }
                sectors += FloppyDisc.Sector(id[0], id[1], id[2], id[3] and 3, data)
                id = null
                i += size + 1
                continue
            }
            i++
        }
        return sectors
    }

    private fun forceInterrupt(value: Int) {
        if (busy) {
            busy = false
            action = null
            eventTime = NEVER
            setDataRequest(false)
        } else {
            typeOne = true
            flags = 0
        }
        if (value and 0x08 != 0) setInterrupt(true)
        motorOffTime = clock.ticks + MOTOR_OFF
        clock.schedule(motorOffTime)
    }

    private fun finish() {
        busy = false
        setDataRequest(false)
        setInterrupt(true)
        motorOffTime = clock.ticks + MOTOR_OFF
        clock.schedule(motorOffTime)
    }

    // ---------------------------------------------------------------- time

    private fun after(ticks: Long, next: () -> Unit) {
        action = next
        eventTime = clock.ticks + ticks
        clock.schedule(eventTime)
    }

    fun update() {
        while (clock.ticks >= eventTime) {
            val next = action
            action = null
            eventTime = NEVER
            next?.invoke()
        }
        if (!busy && clock.ticks >= motorOffTime) {
            motorOn = false
            spunUp = false
            motorOffTime = NEVER
        }
        if (eventTime != NEVER) clock.schedule(eventTime)
        if (motorOffTime != NEVER) clock.schedule(motorOffTime)
    }

    private fun setDataRequest(on: Boolean) {
        dataRequest = on
        ioc.setFloppy(dataRequest, interrupt)
    }

    private fun setInterrupt(on: Boolean) {
        interrupt = on
        ioc.setFloppy(dataRequest, interrupt)
    }

    companion object {
        private const val NEVER = Long.MAX_VALUE
        private const val TICKS_PER_MS = ArcClock.TICKS_PER_SECOND / 1000

        /** One turn at 300 rpm. */
        const val REVOLUTION = ArcClock.TICKS_PER_SECOND / 5

        /** A byte at 250 kbit/s. */
        const val BYTE_TICKS = 32L * ArcClock.TICKS_PER_MICROSECOND
        private const val BYTES_PER_TRACK = 6250

        /** From the ID field to the data field: the ID's CRC and the gap. */
        private const val ID_TO_DATA = 30 * BYTE_TICKS
        private val STEP_MS = longArrayOf(6, 12, 20, 30)
        private const val SETTLE = 30 * TICKS_PER_MS
        private const val MOTOR_OFF = 10 * REVOLUTION

        private const val WRITE_PROTECT = 0x40
        private const val RECORD_NOT_FOUND = 0x10
        private const val LOST_DATA = 0x04
    }
}
