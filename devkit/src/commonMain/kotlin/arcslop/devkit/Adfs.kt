// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.devkit

/** A file or directory on an ADFS disc. */
sealed class AdfsEntry {
    abstract val name: String
}

/**
 * A file: [load] and [exec] are its load and execution addresses or, for a
 * typed file, its type and date (see [Adfs.typedFile]). [attributes] are
 * [Adfs.READ], [Adfs.WRITE] and [Adfs.LOCKED].
 */
class AdfsFile(
    override val name: String,
    val load: Int,
    val exec: Int,
    val data: ByteArray,
    val attributes: Int = Adfs.READ or Adfs.WRITE,
) : AdfsEntry() {
    /** The file type, if the load address holds one (its top 12 bits are set); null for load and exec addresses. */
    val type: Int? get() = if (load ushr 20 == 0xFFF) (load ushr 8) and 0xFFF else null
}

class AdfsDirectory(override val name: String, val entries: List<AdfsEntry>) : AdfsEntry() {
    /** The entry called [name], ignoring case, as RISC OS does. */
    operator fun get(name: String): AdfsEntry? = entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
}

/** A whole disc: its name, the boot option (`*Opt 4`) and the root directory. */
class AdfsDisc(val name: String, val root: AdfsDirectory, val bootOption: Int = 0)

/** The floppy formats the devkit writes, with their image files' size and usual extension. */
enum class AdfsFormat(val imageSize: Int, val extension: String) {
    /** 640K, old map and directories: what ADFS on a BBC Master also reads. */
    L(Adfs.IMAGE_SIZE, "adl"),

    /** 800K, new map and directories: RISC OS's own floppy format. */
    E(AdfsE.IMAGE_SIZE, "adf"),
}

/**
 * ADFS discs: L format here, and E format (see [AdfsE]) through [write] and
 * [read].
 *
 * L-format discs (640K: 80 tracks, 2 sides, 16 sectors of 256 bytes),
 * with the old free space map and old ("Hugo") directories, which RISC OS
 * 3.11 reads and writes like any other floppy. The layout and check bytes
 * are what RISC OS itself writes when it formats a disc and saves to it.
 *
 * Sectors are numbered along side 0 then side 1. The image files (`.adl`)
 * that [write] makes and [read] takes interleave the sides track by track,
 * as other emulators' do.
 */
object Adfs {
    const val READ = 0x01
    const val WRITE = 0x02
    const val LOCKED = 0x04

    const val SECTOR_SIZE = 256
    const val SECTORS = 2560
    const val IMAGE_SIZE = SECTORS * SECTOR_SIZE

    /** The longest name ADFS stores. */
    const val MAX_NAME_LENGTH = 10

    /** A directory holds this many entries at most. */
    const val MAX_ENTRIES = 47

    const val TYPE_BASIC = 0xFFB
    const val TYPE_ABSOLUTE = 0xFF8
    const val TYPE_TEXT = 0xFFF
    const val TYPE_DATA = 0xFFD

    private const val DIRECTORY_SECTORS = 5
    private const val DIRECTORY_SIZE = DIRECTORY_SECTORS * SECTOR_SIZE
    private const val ROOT = 2
    private const val ENTRY_SIZE = 26
    private const val TAIL = 0x4CB
    private const val DIRECTORY_FLAG = 0x08

    /** Characters RISC OS doesn't allow in a name. */
    private const val FORBIDDEN = " $&%@\\^:.#*\"|"

    /**
     * A file of [type] (such as [TYPE_BASIC]), stamped with [time] in
     * centiseconds since the start of 1900, as RISC OS keeps it.
     */
    fun typedFile(name: String, type: Int, data: ByteArray, time: Long = 0): AdfsFile {
        require(type in 0..0xFFF) { "A file type is 3 hex digits" }
        val load = (0xFFF00000.toInt()) or (type shl 8) or ((time ushr 32).toInt() and 0xFF)
        return AdfsFile(name, load, time.toInt(), data)
    }

    /** Centiseconds since the start of 1900 at [unixMillis], for [typedFile]. */
    fun riscOsTime(unixMillis: Long): Long = unixMillis / 10 + 2_208_988_800L * 100

    /** Checks [name] can be stored; returns it, or throws IllegalArgumentException. */
    fun checkName(name: String): String {
        require(name.isNotEmpty()) { "An empty name" }
        require(name.length <= MAX_NAME_LENGTH) { "\"$name\" is longer than $MAX_NAME_LENGTH characters, as ADFS allows" }
        val bad = name.firstOrNull { it.code !in 0x21..0x7E || it in FORBIDDEN }
        require(bad == null) { "\"$name\" has a character ADFS doesn't allow in names: '$bad'" }
        return name
    }

    /** [disc] as an image: `.adl` for [AdfsFormat.L], `.adf` for [AdfsFormat.E]. */
    fun write(disc: AdfsDisc, format: AdfsFormat = AdfsFormat.L): ByteArray = when (format) {
        AdfsFormat.L -> interleave(writeLogical(disc))
        AdfsFormat.E -> AdfsE.write(disc)
    }

    /** [disc] in sector order (side 0, then side 1). */
    fun writeLogical(disc: AdfsDisc): ByteArray {
        val image = ByteArray(IMAGE_SIZE)
        var next = ROOT + DIRECTORY_SECTORS

        fun allocate(bytes: Int): Int {
            val sectors = (bytes + SECTOR_SIZE - 1) / SECTOR_SIZE
            val start = next
            next += sectors
            require(next <= SECTORS) { "The files don't fit on a 640K disc" }
            return start
        }

        fun writeDirectory(directory: AdfsDirectory, at: Int, parent: Int, title: String) {
            require(directory.entries.size <= MAX_ENTRIES) { "${directory.name} has more than $MAX_ENTRIES entries" }
            val names = directory.entries.groupBy { it.name.lowercase() }.values.firstOrNull { it.size > 1 }
            require(names == null) { "Two entries called ${names!![0].name} in ${directory.name}" }
            val bytes = ByteArray(DIRECTORY_SIZE)
            "Hugo".forEachIndexed { i, c -> bytes[1 + i] = c.code.toByte(); bytes[0x4FB + i] = c.code.toByte() }
            // RISC OS keeps the entries in order of name, ignoring case.
            for ((index, entry) in directory.entries.sortedBy { it.name.lowercase() }.withIndex()) {
                val offset = 5 + index * ENTRY_SIZE
                checkName(entry.name)
                val (load, exec, length, start, attributes) = when (entry) {
                    is AdfsFile -> {
                        val start = if (entry.data.isEmpty()) 0 else allocate(entry.data.size)
                        entry.data.copyInto(image, start * SECTOR_SIZE)
                        listOf(entry.load, entry.exec, entry.data.size, start, entry.attributes)
                    }
                    is AdfsDirectory -> {
                        val start = allocate(DIRECTORY_SIZE)
                        writeDirectory(entry, start, at, entry.name)
                        listOf(0xFFFFFD00.toInt(), 0, DIRECTORY_SIZE, start, DIRECTORY_FLAG)
                    }
                }
                writeName(bytes, offset, entry.name, attributes)
                putInt(bytes, offset + 10, load, 4)
                putInt(bytes, offset + 14, exec, 4)
                putInt(bytes, offset + 18, length, 4)
                putInt(bytes, offset + 22, start, 3)
            }
            writeTerminated(bytes, 0x4CC, directory.name, MAX_NAME_LENGTH)
            putInt(bytes, 0x4D6, parent, 3)
            writeTerminated(bytes, 0x4D9, title, 19)
            bytes[0x4FF] = directoryCheck(bytes, directory.entries.size).toByte()
            bytes.copyInto(image, at * SECTOR_SIZE)
        }

        val name = disc.name.take(MAX_NAME_LENGTH)
        writeDirectory(AdfsDirectory(name, disc.root.entries), ROOT, ROOT, name)

        writeFreeSpaceMap(image, SECTORS, next, name, disc.bootOption)
        return image
    }

    /**
     * The old free space map, in sectors 0 and 1 of [image]: one free run,
     * from sector [free] to the end of the disc's [sectors].
     */
    internal fun writeFreeSpaceMap(image: ByteArray, sectors: Int, free: Int, name: String, bootOption: Int) {
        val map0 = 0
        val map1 = SECTOR_SIZE
        putInt(image, map0, free, 3)
        putInt(image, map1, sectors - free, 3)
        // The disc name's characters alternate between the two sectors.
        for (i in 0 until MAX_NAME_LENGTH) {
            val c = name.getOrNull(i)?.code ?: 0
            if (i % 2 == 0) image[map0 + 0xF7 + i / 2] = c.toByte() else image[map1 + 0xF6 + i / 2] = c.toByte()
        }
        putInt(image, map0 + 0xFC, sectors, 3)
        val id = image.fold(0) { sum, b -> (sum * 31 + b) and 0xFFFF }
        putInt(image, map1 + 0xFB, id, 2)
        image[map1 + 0xFD] = bootOption.toByte()
        image[map1 + 0xFE] = 3
        image[map0 + 0xFF] = mapCheck(image, map0).toByte()
        image[map1 + 0xFF] = mapCheck(image, map1).toByte()
    }

    /** Reads an L (`.adl`) or E (`.adf`) image, told apart by size. @throws IllegalArgumentException if it isn't one. */
    fun read(image: ByteArray): AdfsDisc = when (image.size) {
        AdfsE.IMAGE_SIZE -> AdfsE.read(image)
        else -> readLogical(deinterleave(image))
    }

    fun readLogical(image: ByteArray): AdfsDisc {
        require(image.size == IMAGE_SIZE) { "An L-format disc is $IMAGE_SIZE bytes, not ${image.size}" }
        require(image[0xFF].toInt() and 0xFF == mapCheck(image, 0) && image[0x1FF].toInt() and 0xFF == mapCheck(image, SECTOR_SIZE)) {
            "The free space map is broken"
        }
        val name = buildString {
            for (i in 0 until MAX_NAME_LENGTH) {
                val c = if (i % 2 == 0) image[0xF7 + i / 2] else image[SECTOR_SIZE + 0xF6 + i / 2]
                if (c.toInt() and 0xFF !in 0x21..0x7E) break
                append(c.toInt().toChar())
            }
        }

        fun readDirectory(at: Int, name: String, depth: Int): AdfsDirectory {
            require(depth < 32) { "Directories nest too deeply" }
            val bytes = image.copyOfRange(at * SECTOR_SIZE, at * SECTOR_SIZE + DIRECTORY_SIZE)
            require(bytes.decodeToString(1, 5) == "Hugo" && bytes.decodeToString(0x4FB, 0x4FF) == "Hugo") {
                "No directory at sector $at"
            }
            val entries = mutableListOf<AdfsEntry>()
            var offset = 5
            while (offset + ENTRY_SIZE <= TAIL && bytes[offset] != 0.toByte()) {
                var attributes = 0
                val entryName = buildString {
                    for (i in 0 until MAX_NAME_LENGTH) {
                        val b = bytes[offset + i].toInt() and 0xFF
                        if (i < 4 && b and 0x80 != 0) attributes = attributes or (1 shl i)
                        val c = b and 0x7F
                        if (c < 0x21) break
                        append(c.toChar())
                    }
                }
                val load = getInt(bytes, offset + 10, 4)
                val exec = getInt(bytes, offset + 14, 4)
                val length = getInt(bytes, offset + 18, 4)
                val start = getInt(bytes, offset + 22, 3)
                entries += if (attributes and DIRECTORY_FLAG != 0) {
                    readDirectory(start, entryName, depth + 1)
                } else {
                    require(start.toLong() * SECTOR_SIZE + length <= IMAGE_SIZE) { "$entryName runs off the disc" }
                    AdfsFile(entryName, load, exec, image.copyOfRange(start * SECTOR_SIZE, start * SECTOR_SIZE + length), attributes)
                }
                offset += ENTRY_SIZE
            }
            return AdfsDirectory(name, entries)
        }

        return AdfsDisc(name, readDirectory(ROOT, "$", 0), image[SECTOR_SIZE + 0xFD].toInt() and 0xFF)
    }

    /** Sector order to `.adl` order: side 0 track 0, side 1 track 0, side 0 track 1... */
    fun interleave(logical: ByteArray): ByteArray = reorder(logical, toImage = true)

    fun deinterleave(image: ByteArray): ByteArray = reorder(image, toImage = false)

    private fun reorder(from: ByteArray, toImage: Boolean): ByteArray {
        require(from.size == IMAGE_SIZE) { "An L-format disc is $IMAGE_SIZE bytes, not ${from.size}" }
        val track = 16 * SECTOR_SIZE
        val out = ByteArray(IMAGE_SIZE)
        for (side in 0..1) for (t in 0 until 80) {
            val logical = (side * 80 + t) * track
            val interleaved = (t * 2 + side) * track
            if (toImage) from.copyInto(out, interleaved, logical, logical + track)
            else from.copyInto(out, logical, interleaved, interleaved + track)
        }
        return out
    }

    /**
     * A name, with the attribute bits in the top bits of its first four
     * bytes. Short names end in CR, which runs on to the fifth byte, so the
     * name still ends where an attribute bit is set.
     */
    private fun writeName(bytes: ByteArray, offset: Int, name: String, attributes: Int) {
        for ((i, c) in name.withIndex()) bytes[offset + i] = c.code.toByte()
        for (i in name.length until minOf(maxOf(name.length, 4) + 1, MAX_NAME_LENGTH)) bytes[offset + i] = 0x0D
        for (bit in 0 until 4) if (attributes and (1 shl bit) != 0) {
            bytes[offset + bit] = (bytes[offset + bit].toInt() or 0x80).toByte()
        }
    }

    internal fun writeTerminated(bytes: ByteArray, offset: Int, text: String, size: Int) {
        val t = text.take(size)
        for ((i, c) in t.withIndex()) bytes[offset + i] = c.code.toByte()
        if (t.length < size) bytes[offset + t.length] = 0x0D
    }

    /** The check byte at the end of each free space map sector. */
    internal fun mapCheck(image: ByteArray, sector: Int): Int {
        var sum = 255
        for (i in 254 downTo 0) {
            if (sum > 255) sum = (sum and 0xFF) + 1
            sum += image[sector + i].toInt() and 0xFF
        }
        return sum and 0xFF
    }

    /**
     * A directory's check byte: the entries, a word at a time and then byte
     * by byte, and the tail from [tailFrom] (&4CC in an old directory) to
     * [tailTo], each folded in with a 13-bit rotate; then the four bytes of
     * the result exclusive-ORed together.
     */
    internal fun directoryCheck(bytes: ByteArray, entries: Int, tailFrom: Int = 0x4CC, tailTo: Int = 0x4FC): Int {
        val end = 5 + ENTRY_SIZE * entries
        var acc = 0
        var i = 0
        while (i + 4 <= end) {
            acc = acc.rotateRight(13) xor getInt(bytes, i, 4)
            i += 4
        }
        while (i < end) {
            acc = acc.rotateRight(13) xor (bytes[i].toInt() and 0xFF)
            i++
        }
        i = tailFrom
        while (i < tailTo) {
            acc = acc.rotateRight(13) xor getInt(bytes, i, 4)
            i += 4
        }
        return (acc xor (acc ushr 8) xor (acc ushr 16) xor (acc ushr 24)) and 0xFF
    }

    internal fun putInt(bytes: ByteArray, offset: Int, value: Int, size: Int) {
        for (i in 0 until size) bytes[offset + i] = (value ushr (8 * i)).toByte()
    }

    internal fun getInt(bytes: ByteArray, offset: Int, size: Int): Int {
        var value = 0
        for (i in 0 until size) value = value or ((bytes[offset + i].toInt() and 0xFF) shl (8 * i))
        return value
    }
}
