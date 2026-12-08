// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.archimedes

import arcslop.cpu.ArmBus

/**
 * MEMC, the memory controller: it decodes the ARM's address bus for the whole
 * machine, translates logical addresses through its page table, and runs the
 * DMA for VIDC's video, cursor and sound.
 *
 * | Address | Read | Write |
 * |---|---|---|
 * | `&0000000-&1FFFFFF` | Logical RAM, through the page table | Logical RAM |
 * | `&2000000-&2FFFFFF` | Physical RAM | Physical RAM |
 * | `&3000000-&33FFFFF` | IOC and its peripherals | IOC and its peripherals |
 * | `&3400000-&35FFFFF` | Low ROM (none fitted) | VIDC |
 * | `&3600000-&37FFFFF` | Low ROM (none fitted) | MEMC's registers |
 * | `&3800000-&3FFFFFF` | The OS ROM | MEMC's page table |
 *
 * Above logical RAM only supervisor mode may go, except to read ROM. Logical
 * pages carry a protection level: 0 lets user mode read and write, 1 read
 * only, 2 and 3 not at all; in OS mode level 1 is read/write and 2-3 read only.
 * An access MEMC refuses, or to a logical page that isn't mapped, aborts.
 *
 * MEMC's registers and page table are written through the address: the data
 * on the bus is ignored. After reset the ROM also appears at address 0, until
 * the first access above logical RAM, so the ARM finds its reset vector.
 *
 * Machines with less than 2 MiB address their RAM chips by row and column
 * through MEMC's own mapping, which differs for each page size; RISC OS sizes
 * its memory by the mirrors that leaves. This follows MAME's `acorn_memc.cpp`
 * and `aa310.cpp`, as do the encodings of the page table entries.
 */
class Memc(ramSize: Int, rom: ByteArray, private val clock: ArcClock) : ArmBus {
    /** Physical RAM as words; at least 2 MiB, with smaller sizes mirrored inside it. */
    val ram = IntArray(maxOf(ramSize, 0x200000) / 4)
    val ramSize: Int = ramSize
    private val rom = IntArray(ROM_SIZE / 4)

    lateinit var ioc: Ioc
    lateinit var vidc: Vidc

    override var privileged = true
    private var aborted = false

    /** Logical ROM at address 0, from reset until the first access above logical RAM. */
    var romAtZero = true
        private set

    // Control register.
    var pageSize = 0
        private set
    var osMode = false
        private set
    var videoDma = false
        private set
    var soundDma = false
        private set

    /** Logical page to physical page, or -1. */
    private val pages = IntArray(8192) { -1 }
    private val protection = IntArray(8192)

    /** Physical page (with the MEMC number) to logical page, or -1, for MEMC's one-to-one mapping. */
    private val logicalOf = IntArray(512) { -1 }

    // DMA address registers, as physical byte offsets.
    var videoInit = 0
        private set
    var videoStart = 0
        private set
    var videoEnd = 0
        private set
    var cursorInit = 0
        private set
    private var soundStart = 0
    private var soundEnd = 0
    private var soundPointer = 0
    private var soundEndCurrent = 0
    private var videoPointer = 0
    private var cursorPointer = 0

    /** SIRQ: the sound buffer is empty and the next one should be set up. To IOC's IL1. */
    var soundInterrupt = false
        private set

    private var rowLow = IntArray(0)
    private var rowHigh = IntArray(0)
    private val rowMask = when (ramSize) {
        0x80000 -> 0x0FF7FF
        0x100000 -> 0x1FF7FF
        else -> ramSize - 1
    }
    private val rowColumn = ramSize < 0x200000

    init {
        require(ramSize in RAM_SIZES) { "RAM must be 512 KiB, 1, 2 or 4 MiB" }
        require(rom.size <= ROM_SIZE && ROM_SIZE % rom.size == 0) { "The ROM must be 512 KiB, 1 MiB or 2 MiB" }
        // A smaller ROM appears repeated through the 2 MiB.
        for (i in this.rom.indices) {
            val a = (i * 4) % rom.size
            this.rom[i] = (rom[a].toInt() and 0xFF) or ((rom[a + 1].toInt() and 0xFF) shl 8) or
                ((rom[a + 2].toInt() and 0xFF) shl 16) or ((rom[a + 3].toInt() and 0xFF) shl 24)
        }
        buildRowColumnTables()
    }

    fun reset() {
        romAtZero = true
        pageSize = 0
        osMode = false
        videoDma = false
        soundDma = false
        pages.fill(-1)
        protection.fill(0)
        logicalOf.fill(-1)
        videoInit = 0
        videoStart = 0
        videoEnd = 0
        cursorInit = 0
        soundStart = 0
        soundEnd = 0
        soundPointer = 0
        soundEndCurrent = 0
        setSoundInterrupt(false)
        buildRowColumnTables()
    }

    // ---------------------------------------------------------------- the ARM's bus

    override fun abort(): Boolean = aborted.also { aborted = false }

    override fun fetch(address: Int): Int = readWord(address)

    override fun readWord(address: Int): Int {
        if (address < LOGICAL_TOP) {
            if (romAtZero) return rom[(address and ROM_MASK) ushr 2]
            val physical = translate(address, write = false)
            return if (physical < 0) abortAccess() else ramWord(physical)
        }
        return readHigh(address, byte = false)
    }

    override fun readByte(address: Int): Int {
        if (address < LOGICAL_TOP) {
            if (romAtZero) return byteOf(rom[(address and ROM_MASK) ushr 2], address)
            val physical = translate(address, write = false)
            return if (physical < 0) abortAccess() else byteOf(ramWord(physical), address)
        }
        return byteOf(readHigh(address, byte = true), address)
    }

    override fun writeWord(address: Int, value: Int) {
        if (address < LOGICAL_TOP) {
            if (romAtZero) return
            val physical = translate(address, write = true)
            if (physical < 0) abortAccess() else ram[ramIndex(physical)] = value
            return
        }
        writeHigh(address, value, byte = false)
    }

    override fun writeByte(address: Int, value: Int) {
        if (address < LOGICAL_TOP) {
            if (romAtZero) return
            val physical = translate(address, write = true)
            if (physical < 0) abortAccess() else storeByte(physical, value)
            return
        }
        // The ARM puts a stored byte on all four byte lanes.
        writeHigh(address, (value and 0xFF) * 0x01010101, byte = true)
    }

    private fun readHigh(address: Int, byte: Boolean): Int {
        romAtZero = false
        if (address >= ROM_HIGH) return rom[(address and ROM_MASK) ushr 2]
        if (address >= VIDC_BASE) return 0 // no low ROM fitted
        if (!privileged) return abortAccess()
        return if (address < IOC_BASE) {
            ramWord(address and 0xFFFFFF)
        } else {
            ioc.read(address, byte)
        }
    }

    private fun writeHigh(address: Int, value: Int, byte: Boolean) {
        romAtZero = false
        if (!privileged) {
            abortAccess()
            return
        }
        when {
            address < IOC_BASE -> {
                val physical = address and 0xFFFFFF
                if (byte) storeByte(physical, value) else ram[ramIndex(physical)] = value
            }
            address < VIDC_BASE -> ioc.write(address, value)
            address < MEMC_REGISTERS -> vidc.write(value)
            address < ROM_HIGH -> writeRegister(address)
            else -> writePageTable(address)
        }
    }

    private fun abortAccess(): Int {
        aborted = true
        return 0
    }

    /** The physical offset of logical [address], or -1 if MEMC refuses the access. */
    private fun translate(address: Int, write: Boolean): Int {
        val shift = 12 + pageSize
        val page = address ushr shift
        val physicalPage = pages[page]
        if (physicalPage < 0) return -1
        if (!privileged) {
            val allowed = when (protection[page]) {
                0 -> true
                1 -> osMode || !write
                else -> osMode && !write
            }
            if (!allowed) return -1
        }
        return (physicalPage shl shift) or (address and ((1 shl shift) - 1))
    }

    /** Index into [ram] of the word at physical offset [physical]. */
    private fun ramIndex(physical: Int): Int {
        val address = if (rowColumn) {
            (rowLow[physical and 0xFFF] or rowHigh[(physical ushr 12) and 0xFFF]) and rowMask
        } else {
            physical and rowMask
        }
        return address ushr 2
    }

    private fun ramWord(physical: Int): Int = ram[ramIndex(physical)]

    private fun storeByte(physical: Int, value: Int) {
        val index = ramIndex(physical)
        val shift = (physical and 3) * 8
        ram[index] = (ram[index] and (0xFF shl shift).inv()) or ((value and 0xFF) shl shift)
    }

    private fun byteOf(word: Int, address: Int): Int = (word ushr ((address and 3) * 8)) and 0xFF

    /** A debugger's read of the word at logical or physical [address]: no aborts, no side effects. */
    fun peekWord(address: Int): Int = peek(address, ram, pages, romAtZero, pageSize, rowLow, rowHigh)

    /**
     * A copy of RAM and the page table as they are now, read as [peekWord]
     * reads: for a debugger on another thread, which mustn't see the machine
     * change under it. ROM and the I/O space read as they would live (I/O as 0).
     */
    fun frozenView(): (Int) -> Int {
        val ram = ram.copyOf()
        val pages = pages.copyOf()
        val romAtZero = romAtZero
        val pageSize = pageSize
        // The tables are replaced, never changed, when the page size changes.
        val rowLow = rowLow
        val rowHigh = rowHigh
        return { address -> peek(address, ram, pages, romAtZero, pageSize, rowLow, rowHigh) }
    }

    private fun peek(
        address: Int, ram: IntArray, pages: IntArray, romAtZero: Boolean, pageSize: Int, rowLow: IntArray, rowHigh: IntArray,
    ): Int {
        fun ramWord(physical: Int): Int {
            val index = if (rowColumn) (rowLow[physical and 0xFFF] or rowHigh[(physical ushr 12) and 0xFFF]) and rowMask else physical and rowMask
            return ram[index ushr 2]
        }
        val a = address and 0x3FFFFFC
        return when {
            a < LOGICAL_TOP -> when {
                romAtZero -> rom[(a and ROM_MASK) ushr 2]
                else -> {
                    val shift = 12 + pageSize
                    val physicalPage = pages[a ushr shift]
                    if (physicalPage < 0) 0 else ramWord((physicalPage shl shift) or (a and ((1 shl shift) - 1)))
                }
            }
            a < IOC_BASE -> ramWord(a and 0xFFFFFF)
            a >= ROM_HIGH -> rom[(a and ROM_MASK) ushr 2]
            else -> 0
        }
    }

    /** A debugger's write of the word at logical [address] in RAM: no protection, no aborts; unmapped addresses are ignored. */
    fun pokeWord(address: Int, value: Int) {
        if (romAtZero) return
        val physical = physicalAddress(address and 3.inv())
        if (physical >= 0) ram[ramIndex(physical)] = value
    }

    /** The physical offset that logical [address] maps to now, or -1. */
    fun physicalAddress(address: Int): Int {
        if (address >= LOGICAL_TOP) return -1
        val shift = 12 + pageSize
        val physicalPage = pages[address ushr shift]
        return if (physicalPage < 0) -1 else (physicalPage shl shift) or (address and ((1 shl shift) - 1))
    }

    // ---------------------------------------------------------------- registers and page table

    private fun writeRegister(address: Int) {
        val value = ((address ushr 2) and 0x7FFF) * 16
        when ((address ushr 17) and 7) {
            0 -> videoInit = value
            1 -> videoStart = value
            2 -> videoEnd = value
            3 -> cursorInit = value
            4 -> {
                soundStart = value
                setSoundInterrupt(false)
            }
            5 -> soundEnd = value
            6 -> {
                // Sound pointer: start the next buffer now.
                soundPointer = soundStart
                soundEndCurrent = soundEnd
                setSoundInterrupt(true)
            }
            else -> {
                val newPageSize = (address ushr 2) and 3
                if (newPageSize != pageSize) {
                    pageSize = newPageSize
                    pages.fill(-1)
                    logicalOf.fill(-1)
                    buildRowColumnTables()
                }
                videoDma = address and (1 shl 10) != 0
                val sound = address and (1 shl 11) != 0
                if (sound && !soundDma) {
                    soundPointer = soundStart
                    soundEndCurrent = soundEnd
                }
                soundDma = sound
                osMode = address and (1 shl 12) != 0
            }
        }
    }

    private fun writePageTable(address: Int) {
        val physical: Int
        val logical: Int
        val memcNumber: Int
        when (pageSize) {
            0 -> {
                physical = address and 0x7F
                logical = ((address ushr 12) and 0x7FF) or (((address ushr 10) and 3) shl 11)
                memcNumber = (address ushr 7) and 1
            }
            1 -> {
                physical = ((address ushr 1) and 0x3F) or ((address and 1) shl 6)
                logical = ((address ushr 13) and 0x3FF) or (((address ushr 10) and 3) shl 10)
                memcNumber = ((address ushr 7) and 1) or (((address ushr 12) and 1) shl 1)
            }
            2 -> {
                physical = ((address ushr 2) and 0x1F) or ((address and 3) shl 5)
                logical = ((address ushr 14) and 0x1FF) or (((address ushr 10) and 3) shl 9)
                memcNumber = ((address ushr 7) and 1) or (((address ushr 12) and 1) shl 1)
            }
            else -> {
                physical = ((address ushr 3) and 0xF) or ((address and 1) shl 4) or
                    (((address ushr 1) and 1) shl 6) or (((address ushr 2) and 1) shl 5)
                logical = ((address ushr 15) and 0xFF) or (((address ushr 10) and 3) shl 8)
                memcNumber = ((address ushr 7) and 1) or (((address ushr 12) and 1) shl 1)
            }
        }
        val page = physical + memcNumber * 0x80
        // Each physical page answers to one logical page.
        val previous = logicalOf[page]
        if (previous >= 0 && pages[previous] == page) pages[previous] = -1
        val displaced = pages[logical]
        if (displaced >= 0 && logicalOf[displaced] == logical) logicalOf[displaced] = -1
        pages[logical] = page
        protection[logical] = (address ushr 8) and 3
        logicalOf[page] = logical
    }

    private fun buildRowColumnTables() {
        if (!rowColumn) return
        val order = ROW_COLUMN_ORDER[pageSize]
        val mask = ROW_COLUMN_MASK[pageSize]
        fun swap(value: Int): Int {
            var result = 0
            for (i in 0 until 24) if ((value ushr order[i]) and 1 != 0) result = result or (1 shl (23 - i))
            return result and mask
        }
        rowLow = IntArray(4096) { swap(it) }
        rowHigh = IntArray(4096) { swap(it shl 12) }
    }

    // ---------------------------------------------------------------- DMA

    /** Vertical flyback: the video and cursor pointers go back to their starts. */
    fun flyback() {
        videoPointer = videoInit
        cursorPointer = cursorInit
    }

    /** The next byte of the screen, read by video DMA. */
    fun videoByte(): Int {
        val value = byteOf(ramWord(videoPointer), videoPointer)
        videoPointer++
        if (videoPointer >= videoEnd + 16) videoPointer = videoStart
        return value
    }

    /** The next byte of the pointer's image, read by cursor DMA. */
    fun cursorByte(): Int {
        val value = byteOf(ramWord(cursorPointer), cursorPointer)
        cursorPointer++
        return value
    }

    /**
     * Four words of sound for VIDC's FIFO, into [into]. At the end of a buffer
     * the next one starts and SIRQ asks for the one after.
     */
    fun soundWords(into: IntArray) {
        for (i in 0..3) {
            into[i] = ramWord(soundPointer)
            soundPointer += 4
        }
        if (soundPointer > soundEndCurrent) {
            soundPointer = soundStart
            soundEndCurrent = soundEnd
            setSoundInterrupt(true)
        }
    }

    private fun setSoundInterrupt(on: Boolean) {
        soundInterrupt = on
        if (::ioc.isInitialized) ioc.setSoundInterrupt(on)
    }

    companion object {
        val RAM_SIZES = listOf(0x80000, 0x100000, 0x200000, 0x400000)
        const val ROM_SIZE = 0x200000
        private const val ROM_MASK = ROM_SIZE - 1
        const val LOGICAL_TOP = 0x2000000
        const val IOC_BASE = 0x3000000
        const val VIDC_BASE = 0x3400000
        const val MEMC_REGISTERS = 0x3600000
        const val ROM_HIGH = 0x3800000

        /** For each page size, the physical address bit that becomes each bit of the RAM address, from bit 23 down. */
        private val ROW_COLUMN_ORDER = listOf(
            intArrayOf(23, 22, 21, 20, 11, 10, 9, 8, 7, 6, 5, 4, 19, 18, 17, 16, 15, 14, 13, 12, 3, 2, 1, 0),
            intArrayOf(23, 22, 21, 12, 11, 10, 9, 8, 7, 6, 5, 4, 20, 18, 17, 16, 15, 14, 13, 19, 3, 2, 1, 0),
            intArrayOf(23, 22, 21, 12, 11, 10, 9, 8, 7, 6, 5, 4, 20, 18, 17, 16, 15, 14, 13, 19, 3, 2, 1, 0),
            intArrayOf(23, 22, 13, 12, 11, 10, 9, 8, 7, 6, 5, 4, 20, 18, 17, 16, 15, 14, 21, 19, 3, 2, 1, 0),
        )
        private val ROW_COLUMN_MASK = intArrayOf(0xCFF7FF, 0xDFF7FF, 0xDFFFFF, 0xFFFFFF)
    }
}
