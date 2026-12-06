// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.archimedes

/**
 * A floppy disc as tracks of sectors with ID fields, as the 1772 sees it.
 * Formatting a track replaces its sectors with whatever the format wrote.
 *
 * Images are the usual sector dumps, side 0 and side 1 of each track in turn:
 *
 * | Format | Size | Tracks × sides × sectors × bytes |
 * |---|---|---|
 * | ADFS D and E (`.adf`) | 800 KiB | 80 × 2 × 5 × 1024 |
 * | ADFS L (`.adl`) | 640 KiB | 80 × 2 × 16 × 256 |
 * | ADFS M | 320 KiB | 80 × 1 × 16 × 256 |
 * | ADFS S | 160 KiB | 40 × 1 × 16 × 256 |
 *
 * D and E number their sectors from 0, the 256-byte formats from 0 as well.
 */
class FloppyDisc(val tracks: Int, val sides: Int) {
    class Sector(val track: Int, val side: Int, val number: Int, val sizeCode: Int, val data: ByteArray)

    private val layout = Array(sides) { Array(tracks) { mutableListOf<Sector>() } }

    var writeProtected = false

    /** Counts changes, so a front end can tell when to save. */
    var changes = 0L
        private set

    fun sectors(side: Int, track: Int): List<Sector> =
        if (side < sides && track in 0 until tracks) layout[side][track] else emptyList()

    fun replaceTrack(side: Int, track: Int, sectors: List<Sector>) {
        if (side >= sides || track !in 0 until tracks) return
        layout[side][track].clear()
        layout[side][track].addAll(sectors)
        changes++
    }

    fun changed() {
        changes++
    }

    /** The disc as a sector dump, in the layout it was made with (sectors in ID order). */
    fun toImage(): ByteArray {
        val out = ArrayList<Byte>()
        for (track in 0 until tracks) {
            for (side in 0 until sides) {
                for (sector in layout[side][track].sortedBy { it.number }) out.addAll(sector.data.toList())
            }
        }
        return out.toByteArray()
    }

    companion object {
        /** A disc from an image of one of the sizes in the table above. */
        fun fromImage(image: ByteArray): FloppyDisc {
            val format = Format.entries.firstOrNull { it.size == image.size }
                ?: throw IllegalArgumentException("Unknown disc image size ${image.size}: expected an ADFS S, M, L, D or E image")
            val disc = FloppyDisc(format.tracks, format.sides)
            var offset = 0
            for (track in 0 until format.tracks) {
                for (side in 0 until format.sides) {
                    val sectors = (0 until format.sectors).map { number ->
                        val data = image.copyOfRange(offset, offset + format.sectorSize)
                        offset += format.sectorSize
                        Sector(track, side, number, format.sizeCode, data)
                    }
                    disc.layout[side][track].addAll(sectors)
                }
            }
            return disc
        }

        /** An unformatted double-sided 80-track disc, for formatting. */
        fun blank(): FloppyDisc = FloppyDisc(80, 2)
    }

    enum class Format(val tracks: Int, val sides: Int, val sectors: Int, val sectorSize: Int) {
        E(80, 2, 5, 1024),
        L(80, 2, 16, 256),
        M(80, 1, 16, 256),
        S(40, 1, 16, 256),
        ;

        val size get() = tracks * sides * sectors * sectorSize
        val sizeCode get() = when (sectorSize) {
            128 -> 0
            256 -> 1
            512 -> 2
            else -> 3
        }
    }
}
