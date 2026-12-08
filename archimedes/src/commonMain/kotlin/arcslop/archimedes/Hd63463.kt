// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.archimedes

/**
 * A hard disc for the ST506 controller: [sectorsPerTrack] sectors of 256
 * bytes on each of [heads] surfaces, cylinder by cylinder, as RISC OS's ADFS
 * numbers them. The image is those sectors in order, with nothing else, so
 * its size gives the number of cylinders.
 */
class HardDisc(val data: ByteArray, val heads: Int = HEADS, val sectorsPerTrack: Int = SECTORS_PER_TRACK) {
    init {
        require(data.size % (heads * sectorsPerTrack * SECTOR_SIZE) == 0 && data.isNotEmpty()) {
            "A hard disc image is whole cylinders of ${heads * sectorsPerTrack * SECTOR_SIZE} bytes"
        }
    }

    val cylinders: Int get() = data.size / (heads * sectorsPerTrack * SECTOR_SIZE)

    /** Bumped by every write; something saving the image compares it with what it saved last. */
    var changes = 0L
        internal set

    /** The byte offset of a sector, or -1 if there's no such sector. */
    fun offset(cylinder: Int, head: Int, sector: Int): Int =
        if (cylinder in 0 until cylinders && head in 0 until heads && sector in 0 until sectorsPerTrack) {
            ((cylinder * heads + head) * sectorsPerTrack + sector) * SECTOR_SIZE
        } else {
            -1
        }

    companion object {
        const val SECTOR_SIZE = 256
        const val HEADS = 4
        const val SECTORS_PER_TRACK = 32

        /** A 20MB drive of the kind the A4x0 machines had: 615 cylinders (a Seagate ST225's). */
        const val CYLINDERS_20MB = 615

        fun blank(cylinders: Int = CYLINDERS_20MB) = HardDisc(ByteArray(cylinders * HEADS * SECTORS_PER_TRACK * SECTOR_SIZE))
    }
}

/**
 * The Hitachi HD63463 hard disc controller of the A410/1, A420/1, A440 and
 * A440/1, for two ST506 drives, on IOC bank 5 at `&32D0000`. This models it
 * as RISC OS's ADFS drives it, which is all that runs here; ADFS's own
 * driver source, published by RISC OS Open, is the reference.
 *
 * Registers are 16 bits wide, at these offsets:
 *
 * | Offset | Read | Write |
 * |---|---|---|
 * | `&00` | | Command |
 * | `&04` | | Parameter: 8 writes of 16 bits fill the 16-byte block |
 * | `&08` `&0C` | Data, 2 bytes at a time | |
 * | `&20` | Status, in bits 8-15 | |
 * | `&24` | Result: the sense byte, then more | |
 * | `&28` `&2C` | | Data |
 *
 * Data has two addresses each way as ADFS moves it with LDM and STM of two
 * registers on a MEMC1a. ADFS finds the controller by aborting a command:
 * the result is then &04, command aborted.
 *
 * Parameters for reads and writes: bytes 0-3 the head (mod 8), drive (1 or 2)
 * and cylinder; bytes 4-7 the sector, head and sector count. Each sector
 * moves as 128 halfwords; when a command ends, the status shows command end
 * (or seek end). Either way the controller's request line, IOC's IL3, is
 * set, and ADFS reads the status to see which. Commands finish at once:
 * there is no seek or rotation time.
 */
class Hd63463(private val ioc: Ioc) : IocPeripheral {
    /** Drives 1 and 2 (ADFS's :4 and :5): index 0 and 1. */
    val drives = arrayOfNulls<HardDisc>(2)

    private val parameters = ByteArray(16)
    private var parameterIndex = 0

    private var status = 0
    private val results = IntArray(8)
    private var resultIndex = 0

    private val cylinder = IntArray(2)

    /** Sectors per track and heads, from Specify: the transfer moves on to the next head after the last sector. */
    private var specifiedSectors = 32
    private var specifiedHeads = 8

    // A data transfer under way.
    private var transfer = Transfer.NONE
    private var drive: HardDisc? = null
    private var transferCylinder = 0
    private var transferHead = 0
    private var transferSector = 0
    private var remaining = 0
    private val buffer = ByteArray(HardDisc.SECTOR_SIZE)
    private var bufferIndex = 0

    private enum class Transfer { NONE, READ, WRITE, FORMAT, READ_ID }

    override fun read(offset: Int): Int = when (offset and 0x3C) {
        0x08, 0x0C -> readData()
        0x24 -> results[resultIndex].also { resultIndex = (resultIndex + 1) % results.size }
        else -> status shl 8
    }

    override fun write(offset: Int, value: Int) {
        when (offset and 0x3C) {
            0x00 -> command(value and 0xFF)
            0x04 -> {
                parameters[parameterIndex] = value.toByte()
                parameters[parameterIndex + 1] = (value ushr 8).toByte()
                parameterIndex = (parameterIndex + 2) % parameters.size
            }
            0x28, 0x2C -> writeData(value)
        }
    }

    /** A debugger's view of the status register. */
    fun peekStatus(): Int = status shl 8

    private fun parameter(i: Int) = parameters[i].toInt() and 0xFF

    private fun command(code: Int) {
        parameterIndex = 0
        resultIndex = 0
        results.fill(0)
        transfer = Transfer.NONE
        status = 0
        setLines()
        val unit = parameter(1) and 3
        when (code) {
            ABORT -> {
                end(ABORTED)
                status = status or ABNORMAL_END
                setLines()
            }
            RECALL, POLLING_ON -> Unit
            SPECIFY -> {
                specifiedSectors = parameter(6) + 1
                specifiedHeads = (parameter(7) and 7) + 1
                end(0)
            }
            CHECK_DRIVE -> end(if (disc(unit) == null) NOT_READY else 0)
            RESTORE, SEEK -> {
                val disc = disc(unit)
                if (disc == null) {
                    seekEnd(NOT_READY)
                } else {
                    cylinder[unit - 1] = if (code == RESTORE) 0 else parameter(2) or (parameter(3) shl 8)
                    seekEnd(0)
                }
            }
            READ, WRITE, CHECK_DATA -> startTransfer(code, unit)
            FORMAT -> {
                val disc = disc(unit) ?: return end(NOT_READY)
                drive = disc
                transferCylinder = cylinder[unit - 1]
                transferHead = parameter(0) and 7
                remaining = parameter(2) or (parameter(3) shl 8)
                transfer = Transfer.FORMAT
                bufferIndex = 0
                setLines()
            }
            READ_ID -> {
                val disc = disc(unit) ?: return end(NOT_READY)
                // The IDs of the track's sectors, 4 bytes each: cylinder, head, sector, size code (1 = 256 bytes).
                buffer.fill(0)
                for (s in 0 until minOf(disc.sectorsPerTrack, buffer.size / 4)) {
                    buffer[s * 4] = cylinder[unit - 1].toByte()
                    buffer[s * 4 + 1] = (parameter(0) and 7).toByte()
                    buffer[s * 4 + 2] = s.toByte()
                    buffer[s * 4 + 3] = 1
                }
                transfer = Transfer.READ_ID
                bufferIndex = 0
                setLines()
            }
            else -> end(0)
        }
    }

    private fun disc(unit: Int): HardDisc? = if (unit in 1..2) drives[unit - 1] else null

    private fun startTransfer(code: Int, unit: Int) {
        val disc = disc(unit) ?: return end(NOT_READY)
        drive = disc
        transferCylinder = parameter(2) or (parameter(3) shl 8)
        cylinder[unit - 1] = transferCylinder
        transferSector = parameter(4)
        transferHead = parameter(5)
        remaining = parameter(6) or (parameter(7) shl 8)
        if (remaining == 0) return end(0)
        when (code) {
            CHECK_DATA -> {
                // Every sector there is reads back.
                while (remaining > 0) {
                    if (sectorOffset() < 0) return end(NO_SECTOR, remaining)
                    nextSector()
                }
                end(0)
            }
            READ -> {
                transfer = Transfer.READ
                loadSector()
            }
            else -> {
                if (sectorOffset() < 0) return end(NO_SECTOR, remaining)
                transfer = Transfer.WRITE
                bufferIndex = 0
                setLines()
            }
        }
    }

    private fun sectorOffset(): Int = drive?.offset(transferCylinder, transferHead, transferSector) ?: -1

    private fun nextSector() {
        remaining--
        transferSector++
        if (transferSector >= specifiedSectors) {
            transferSector = 0
            transferHead++
        }
    }

    /** Fills the buffer with the next sector to read, or ends the command. */
    private fun loadSector() {
        val at = sectorOffset()
        if (at < 0) return end(NO_SECTOR, remaining)
        drive!!.data.copyInto(buffer, 0, at, at + HardDisc.SECTOR_SIZE)
        bufferIndex = 0
        setLines()
    }

    private fun readData(): Int {
        if (transfer != Transfer.READ && transfer != Transfer.READ_ID) return 0
        val value = (buffer[bufferIndex].toInt() and 0xFF) or ((buffer[bufferIndex + 1].toInt() and 0xFF) shl 8)
        bufferIndex += 2
        if (bufferIndex == buffer.size) {
            if (transfer == Transfer.READ_ID) {
                end(0)
            } else {
                nextSector()
                if (remaining == 0) end(0) else loadSector()
            }
        }
        return value
    }

    private fun writeData(value: Int) {
        if (transfer != Transfer.WRITE && transfer != Transfer.FORMAT) return
        buffer[bufferIndex] = value.toByte()
        buffer[bufferIndex + 1] = (value ushr 8).toByte()
        bufferIndex += 2
        if (bufferIndex < buffer.size) return
        val disc = drive!!
        if (transfer == Transfer.FORMAT) {
            // The block holds the sector IDs; formatting leaves the track blank.
            for (s in 0 until disc.sectorsPerTrack) {
                val at = disc.offset(transferCylinder, transferHead, s)
                if (at >= 0) disc.data.fill(0, at, at + HardDisc.SECTOR_SIZE)
            }
            disc.changes++
            return end(0)
        }
        val at = sectorOffset()
        if (at < 0) return end(NO_SECTOR, remaining)
        buffer.copyInto(disc.data, at)
        disc.changes++
        nextSector()
        if (remaining == 0) {
            end(0)
        } else if (sectorOffset() < 0) {
            end(NO_SECTOR, remaining)
        } else {
            bufferIndex = 0
            setLines()
        }
    }

    /** The command has ended: [sense] is the sense status byte, 0 if all went well. */
    private fun end(sense: Int, left: Int = 0) {
        transfer = Transfer.NONE
        status = COMMAND_END or (if (sense != 0) DRIVE_ERROR else 0)
        results[0] = sense
        results[4] = left
        setLines()
    }

    private fun seekEnd(sense: Int) {
        status = SEEK_END or (if (sense != 0) DRIVE_ERROR else 0)
        results[0] = sense
        setLines()
    }

    private fun setLines() {
        val dataRequest = transfer != Transfer.NONE
        val interrupt = status and (COMMAND_END or SEEK_END or DRIVE_ERROR or ABNORMAL_END) != 0
        ioc.setHardDisc(dataRequest || interrupt)
    }

    companion object {
        // Status bits, as read in bits 8-15.
        const val POLLING = 0x02
        const val ABNORMAL_END = 0x04
        const val DRIVE_ERROR = 0x08
        const val SEEK_END = 0x10
        const val COMMAND_END = 0x20
        const val PARAMETER_REJECTED = 0x40
        const val BUSY = 0x80

        // Commands ADFS gives.
        const val RECALL = 0x08
        const val POLLING_ON = 0x10
        const val CHECK_DRIVE = 0x28
        const val READ = 0x40
        const val CHECK_DATA = 0x48
        const val READ_ID = 0x60
        const val WRITE = 0x87
        const val FORMAT = 0xA3
        const val SEEK = 0xC0
        const val RESTORE = 0xC8
        const val SPECIFY = 0xE8
        const val ABORT = 0xF0

        // Sense status bytes.
        const val ABORTED = 0x04
        const val NOT_READY = 0x20
        const val NO_SECTOR = 0x60
    }
}
