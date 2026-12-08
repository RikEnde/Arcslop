// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.archimedes

/**
 * What RISC OS 3.11 keeps where in the PCF8583's 256 bytes, as far as
 * Arcslop needs to know: found by configuring RISC OS and watching the bytes
 * change.
 */
object Cmos {
    /** Bits 0-2: floppy drives; bits 3-5: ST506 hard discs (`*Configure Floppies`, `*Configure HardDiscs`). */
    const val DRIVES = 0xC7

    /** RISC OS checks the configuration with this: the sum of bytes &10-&FF but this one, plus 1. */
    const val CHECKSUM = 0x3F

    fun checksum(data: ByteArray): Int {
        var sum = 1
        for (i in 0x10..0xFF) if (i != CHECKSUM) sum += data[i].toInt() and 0xFF
        return sum and 0xFF
    }

    fun isValid(data: ByteArray): Boolean = data[CHECKSUM].toInt() and 0xFF == checksum(data)

    fun hardDiscs(data: ByteArray): Int = (data[DRIVES].toInt() ushr 3) and 7

    /** [data] with [count] hard discs configured, and the checksum to match. */
    fun withHardDiscs(data: ByteArray, count: Int): ByteArray {
        require(count in 0..2) { "ADFS takes 0 to 2 ST506 hard discs" }
        val copy = data.copyOf()
        copy[DRIVES] = ((copy[DRIVES].toInt() and 0x38.inv()) or (count shl 3)).toByte()
        copy[CHECKSUM] = checksum(copy).toByte()
        return copy
    }

    /**
     * RISC OS's default configuration for [model]: what it writes when a
     * machine is switched on with DELETE held, found by doing that on a
     * machine of its own. A model with a hard disc fitted has one configured,
     * as it would have from the factory.
     */
    fun defaults(rom: ByteArray, model: ArcModel): ByteArray {
        val machine = ArcMachine(rom, model)
        machine.keyboard.press(ArcKey.DELETE)
        // RISC OS writes the defaults about six seconds in, over half a second: wait until they stop changing.
        var last = machine.cmos.data.copyOf()
        repeat(80) {
            machine.runForSeconds(0.25)
            val data = machine.cmos.data.copyOf()
            if (isValid(data) && data.drop(0x40).any { it != 0.toByte() } && data.contentEquals(last)) {
                return if (model.hardDisc) withHardDiscs(data, 1) else data
            }
            last = data
        }
        throw IllegalStateException("RISC OS didn't write its default configuration")
    }
}
