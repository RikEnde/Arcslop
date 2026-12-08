// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.devkit

/**
 * ADFS E-format discs (800K: 80 tracks, 2 sides, 5 sectors of 1024 bytes),
 * with the new map and new ("Nick") directories. The layout and check bytes
 * are what RISC OS 3.11 writes when it formats an E disc and saves to it.
 *
 * Sectors are numbered track by track, side 0 then side 1 of each, which is
 * also the order of `.adf` images.
 *
 * The map is one zone, in sectors 0 and 1 (a copy). After a 4-byte header
 * come the 60-byte disc record and then one bit for every 128 bytes of the
 * disc. Space is handed out in fragments: a run of bits that starts with a
 * 15-bit fragment ID and ends with a 1. Fragment 2 holds the two map
 * sectors and the root directory; free space is fragments with ID 0, linked
 * from the header. A directory entry points at its object with an indirect
 * address: the fragment ID times 256, plus 1 + the sector within the
 * fragment when small objects share one.
 */
internal object AdfsE {
    const val SECTOR_SIZE = 1024
    const val SECTORS = 800
    const val IMAGE_SIZE = SECTORS * SECTOR_SIZE

    /** A directory holds this many entries at most. */
    const val MAX_ENTRIES = 77

    private const val DIRECTORY_SIZE = 2048
    private const val DIRECTORY_SECTORS = DIRECTORY_SIZE / SECTOR_SIZE
    private const val ENTRY_SIZE = 26
    private const val TAIL = DIRECTORY_SIZE - 41
    private const val READ_ATTRIBUTES = 0x3F
    private const val DIRECTORY_FLAG = 0x08

    private const val ID_LENGTH = 15
    private const val BYTES_PER_BIT = 128
    private const val BITS_PER_SECTOR = SECTOR_SIZE / BYTES_PER_BIT
    private const val DISC_RECORD = 4
    private const val ZONE_SPARE = 0x520

    /** Map bit 0, which stands for disc address 0, counted from the start of the map sector. */
    private const val FIRST_BIT = 8 * (DISC_RECORD + 60)

    /** A fragment can't be shorter than its ID and end bit: 2K. */
    private const val MIN_FRAGMENT_SECTORS = (ID_LENGTH + 1 + BITS_PER_SECTOR - 1) / BITS_PER_SECTOR

    private const val MAP_FRAGMENT = 2
    private const val ROOT_SECTOR = 2
    private const val ROOT = MAP_FRAGMENT shl 8 or (ROOT_SECTOR + 1)

    /** Where each object goes: its first sector on the disc and its indirect address. */
    private class Place(val sector: Int, val address: Int)

    /** [disc] as an image; [id] is the disc ID, by default one made from the contents. */
    fun write(disc: AdfsDisc, id: Int? = null): ByteArray {
        val image = ByteArray(IMAGE_SIZE)
        val name = disc.name.take(Adfs.MAX_NAME_LENGTH)
        // Fragments in disc order: ID, first sector, sectors.
        val fragments = mutableListOf(Triple(MAP_FRAGMENT, 0, ROOT_SECTOR + DIRECTORY_SECTORS))
        var next = ROOT_SECTOR + DIRECTORY_SECTORS
        var nextId = MAP_FRAGMENT + 1

        fun fragment(sectors: Int): Pair<Int, Int> {
            val length = maxOf(sectors, MIN_FRAGMENT_SECTORS)
            require(next + length <= SECTORS) { "The files don't fit on an 800K disc" }
            val id = nextId++
            fragments += Triple(id, next, length)
            next += length
            return id to (next - length)
        }

        val places = HashMap<AdfsEntry, Place>()

        /** Lays out [directory]'s entries, and theirs: big objects get a fragment each, small files share one. */
        fun layOut(directory: AdfsDirectory) {
            require(directory.entries.size <= MAX_ENTRIES) { "${directory.name} has more than $MAX_ENTRIES entries" }
            val small = mutableListOf<AdfsFile>()
            for (entry in directory.entries) {
                val sectors = when (entry) {
                    is AdfsFile -> (entry.data.size + SECTOR_SIZE - 1) / SECTOR_SIZE
                    is AdfsDirectory -> DIRECTORY_SECTORS
                }
                if (entry is AdfsFile && sectors < MIN_FRAGMENT_SECTORS) {
                    small += entry
                } else {
                    val (id, sector) = fragment(sectors)
                    places[entry] = Place(sector, id shl 8)
                }
            }
            if (small.isNotEmpty()) {
                // Each takes a whole sector of the shared fragment (an empty file too).
                val (id, sector) = fragment(small.size)
                for ((i, file) in small.withIndex()) places[file] = Place(sector + i, id shl 8 or (i + 1))
            }
            for (entry in directory.entries) if (entry is AdfsDirectory) layOut(entry)
        }

        fun writeDirectory(directory: AdfsDirectory, at: Place, parent: Int, title: String) {
            val bytes = directoryBytes(directory, parent, title) { entry ->
                val place = places.getValue(entry)
                when (entry) {
                    is AdfsFile -> entry.data.copyInto(image, place.sector * SECTOR_SIZE)
                    is AdfsDirectory -> writeDirectory(entry, place, at.address, entry.name)
                }
                place.address
            }
            bytes.copyInto(image, at.sector * SECTOR_SIZE)
        }

        val root = AdfsDirectory(name, disc.root.entries)
        val rootPlace = Place(ROOT_SECTOR, ROOT)
        layOut(root)
        // Too little left for a free fragment: the last fragment takes it.
        if (SECTORS - next in 1 until MIN_FRAGMENT_SECTORS) {
            val (id, start, length) = fragments.removeLast()
            fragments += Triple(id, start, length + SECTORS - next)
            next = SECTORS
        }
        writeDirectory(root, rootPlace, ROOT, name)

        // The map.
        val map = ByteArray(SECTOR_SIZE)
        fun setBit(bit: Int) {
            map[bit / 8] = (map[bit / 8].toInt() or (1 shl (bit % 8))).toByte()
        }
        fun putFragment(id: Int, sector: Int, sectors: Int) {
            val start = FIRST_BIT + sector * BITS_PER_SECTOR
            for (b in 0 until ID_LENGTH) if (id and (1 shl b) != 0) setBit(start + b)
            setBit(start + sectors * BITS_PER_SECTOR - 1)
        }
        for ((id, sector, sectors) in fragments) putFragment(id, sector, sectors)
        var freeLink = 0
        if (next < SECTORS) {
            // One free fragment to the end of the disc, the last in the free list.
            putFragment(0, next, SECTORS - next)
            freeLink = FIRST_BIT + next * BITS_PER_SECTOR - 8
        }
        Adfs.putInt(map, 1, 0x8000 or freeLink, 2)
        map[3] = 0xFF.toByte() // The cross check: one zone, so its own is all ones.
        writeDiscRecord(map, name, disc.bootOption, id ?: discId(image))
        map[0] = zoneCheck(map).toByte()
        map.copyInto(image, 0)
        map.copyInto(image, SECTOR_SIZE)
        return image
    }

    /**
     * A new ("Nick") directory: 2048 bytes, up to 77 entries of 26 bytes, in
     * order of name. [address] places each entry (writing it as it does) and
     * gives the disc address to store; [parent] is the parent's.
     */
    internal fun directoryBytes(directory: AdfsDirectory, parent: Int, title: String, address: (AdfsEntry) -> Int): ByteArray {
        require(directory.entries.size <= MAX_ENTRIES) { "${directory.name} has more than $MAX_ENTRIES entries" }
        val names = directory.entries.groupBy { it.name.lowercase() }.values.firstOrNull { it.size > 1 }
        require(names == null) { "Two entries called ${names!![0].name} in ${directory.name}" }
        val bytes = ByteArray(DIRECTORY_SIZE)
        "Nick".forEachIndexed { i, c -> bytes[1 + i] = c.code.toByte(); bytes[TAIL + 36 + i] = c.code.toByte() }
        // RISC OS keeps the entries in order of name, ignoring case.
        for ((index, entry) in directory.entries.sortedBy { it.name.lowercase() }.withIndex()) {
            val offset = 5 + index * ENTRY_SIZE
            Adfs.checkName(entry.name)
            val (load, exec, length, attributes) = when (entry) {
                is AdfsFile -> listOf(entry.load, entry.exec, entry.data.size, entry.attributes)
                is AdfsDirectory -> listOf(0xFFFFFD00.toInt(), 0, DIRECTORY_SIZE, DIRECTORY_FLAG)
            }
            Adfs.writeTerminated(bytes, offset, entry.name, Adfs.MAX_NAME_LENGTH)
            Adfs.putInt(bytes, offset + 10, load, 4)
            Adfs.putInt(bytes, offset + 14, exec, 4)
            Adfs.putInt(bytes, offset + 18, length, 4)
            Adfs.putInt(bytes, offset + 22, address(entry), 3)
            bytes[offset + 25] = attributes.toByte()
        }
        Adfs.putInt(bytes, TAIL + 3, parent, 3)
        Adfs.writeTerminated(bytes, TAIL + 6, title, 19)
        Adfs.writeTerminated(bytes, TAIL + 25, title, Adfs.MAX_NAME_LENGTH)
        bytes[DIRECTORY_SIZE - 1] = Adfs.directoryCheck(bytes, directory.entries.size, TAIL + 1, DIRECTORY_SIZE - 4).toByte()
        return bytes
    }

    /** One entry of a directory as stored: [address] is where the object is, as the disc's map counts. */
    internal class Entry(val name: String, val load: Int, val exec: Int, val length: Int, val address: Int, val attributes: Int) {
        val isDirectory: Boolean get() = attributes and DIRECTORY_FLAG != 0
    }

    /**
     * A new directory's entries, read from [bytes]. It is signed "Nick", or
     * "Hugo" as RISC OS 3.11 signs those it makes on old-map hard discs.
     */
    internal fun directoryEntries(bytes: ByteArray, where: String): List<Entry> {
        val signature = bytes.decodeToString(1, 5)
        require(bytes.size == DIRECTORY_SIZE && (signature == "Nick" || signature == "Hugo") && bytes.decodeToString(TAIL + 36, TAIL + 40) == signature) {
            "No directory at $where"
        }
        val entries = mutableListOf<Entry>()
        var offset = 5
        while (offset + ENTRY_SIZE <= TAIL && bytes[offset] != 0.toByte()) {
            val entryName = buildString {
                for (k in 0 until Adfs.MAX_NAME_LENGTH) {
                    val c = bytes[offset + k].toInt() and 0xFF
                    if (c < 0x21) break
                    append(c.toChar())
                }
            }
            val load = Adfs.getInt(bytes, offset + 10, 4)
            val exec = Adfs.getInt(bytes, offset + 14, 4)
            val length = Adfs.getInt(bytes, offset + 18, 4)
            val at = Adfs.getInt(bytes, offset + 22, 3)
            entries += Entry(entryName, load, exec, length, at, bytes[offset + 25].toInt() and READ_ATTRIBUTES)
            offset += ENTRY_SIZE
        }
        return entries
    }

    internal const val NEW_DIRECTORY_SIZE = DIRECTORY_SIZE

    private fun writeDiscRecord(map: ByteArray, name: String, bootOption: Int, id: Int) {
        val record = intArrayOf(10, 5, 2, 2, ID_LENGTH, 7, 1, bootOption, 0, 1)
        record.forEachIndexed { i, v -> map[DISC_RECORD + i] = v.toByte() }
        Adfs.putInt(map, DISC_RECORD + 10, ZONE_SPARE, 2)
        Adfs.putInt(map, DISC_RECORD + 12, ROOT, 4)
        Adfs.putInt(map, DISC_RECORD + 16, IMAGE_SIZE, 4)
        Adfs.putInt(map, DISC_RECORD + 20, id, 2)
        // The name, padded with spaces.
        for (i in 0 until Adfs.MAX_NAME_LENGTH) map[DISC_RECORD + 22 + i] = (name.getOrNull(i)?.code ?: 0x20).toByte()
    }

    private fun discId(image: ByteArray): Int = image.fold(0) { sum, b -> (sum * 31 + b) and 0xFFFF }

    /** Reads an `.adf` E image. @throws IllegalArgumentException if it isn't one. */
    fun read(image: ByteArray): AdfsDisc {
        require(image.size == IMAGE_SIZE) { "An E-format disc is $IMAGE_SIZE bytes, not ${image.size}" }
        val map = image.copyOfRange(0, SECTOR_SIZE)
        require(map[0].toInt() and 0xFF == zoneCheck(map)) { "The map is broken" }
        require(map[DISC_RECORD].toInt() == 10 && map[DISC_RECORD + 4].toInt() == ID_LENGTH && map[DISC_RECORD + 9].toInt() == 1) {
            "Not an E-format disc"
        }
        val name = buildString {
            for (i in 0 until Adfs.MAX_NAME_LENGTH) {
                val c = map[DISC_RECORD + 22 + i].toInt() and 0xFF
                if (c !in 0x21..0x7E) break
                append(c.toChar())
            }
        }

        // Each fragment's pieces, in disc order, as byte ranges.
        val pieces = HashMap<Int, MutableList<IntRange>>()
        fun bit(i: Int) = (map[i / 8].toInt() ushr (i % 8)) and 1
        val end = FIRST_BIT + IMAGE_SIZE / BYTES_PER_BIT
        var i = FIRST_BIT
        while (i < end) {
            var id = 0
            for (b in 0 until ID_LENGTH) id = id or (bit(i + b) shl b)
            var j = i + ID_LENGTH
            while (j < end && bit(j) == 0) j++
            require(j < end) { "The map runs off the disc" }
            if (id != 0) {
                val from = (i - FIRST_BIT) * BYTES_PER_BIT
                pieces.getOrPut(id) { mutableListOf() } += from until (j + 1 - FIRST_BIT) * BYTES_PER_BIT
            }
            i = j + 1
        }

        fun objectBytes(address: Int, length: Int): ByteArray {
            val ranges = pieces[address ushr 8] ?: throw IllegalArgumentException("No fragment &%X".format(address ushr 8))
            val all = ranges.flatMap { image.copyOfRange(it.first, it.last + 1).asList() }
            val offset = if (address and 0xFF == 0) 0 else ((address and 0xFF) - 1) * SECTOR_SIZE
            require(offset + length <= all.size) { "An object runs off its fragment" }
            return all.subList(offset, offset + length).toByteArray()
        }

        fun readDirectory(address: Int, name: String, depth: Int): AdfsDirectory {
            require(depth < 32) { "Directories nest too deeply" }
            val entries = directoryEntries(objectBytes(address, DIRECTORY_SIZE), "&%X".format(address)).map {
                if (it.isDirectory) {
                    readDirectory(it.address, it.name, depth + 1)
                } else {
                    AdfsFile(it.name, it.load, it.exec, if (it.length == 0) ByteArray(0) else objectBytes(it.address, it.length), it.attributes and 0x07)
                }
            }
            return AdfsDirectory(name, entries)
        }

        return AdfsDisc(name, readDirectory(ROOT, "$", 0), map[DISC_RECORD + 7].toInt() and 0xFF)
    }

    /**
     * The map sector's check byte (its first): the sector's bytes summed in
     * four lanes, from the end, with each lane's carry going into the next.
     */
    internal fun zoneCheck(map: ByteArray): Int {
        fun at(i: Int) = map[i].toInt() and 0xFF
        var s0 = 0
        var s1 = 0
        var s2 = 0
        var s3 = 0
        var rover = SECTOR_SIZE - 4
        while (rover > 0) {
            s0 += at(rover) + (s3 ushr 8); s3 = s3 and 0xFF
            s1 += at(rover + 1) + (s0 ushr 8); s0 = s0 and 0xFF
            s2 += at(rover + 2) + (s1 ushr 8); s1 = s1 and 0xFF
            s3 += at(rover + 3) + (s2 ushr 8); s2 = s2 and 0xFF
            rover -= 4
        }
        s0 += s3 ushr 8
        s1 += at(1) + (s0 ushr 8)
        s2 += at(2) + (s1 ushr 8)
        s3 += at(3) + (s2 ushr 8)
        return (s0 xor s1 xor s2 xor s3) and 0xFF
    }
}
