// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.devkit

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class RiscOsZipTest {
    /** The Acorn extra field: "ARC0", load, exec and attributes (20 bytes), claiming [claimed] bytes as SparkFS does. */
    private fun acorn(load: Int, exec: Int, attributes: Int, claimed: Int = 24): ByteArray {
        val field = ByteArray(24)
        Adfs.putInt(field, 0, 0x4341, 2)
        Adfs.putInt(field, 2, claimed, 2)
        "ARC0".forEachIndexed { i, c -> field[4 + i] = c.code.toByte() }
        Adfs.putInt(field, 8, load, 4)
        Adfs.putInt(field, 12, exec, 4)
        Adfs.putInt(field, 16, attributes, 4)
        return field
    }

    /**
     * A zip as SparkFS makes them: an application directory, a file whose
     * RISC OS name has a `/` (a `.` in the zip), and a file with no Acorn
     * field. Each Acorn field claims 24 bytes and holds 20, which Java's own
     * reader refuses.
     */
    private fun sparkZip(): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            fun put(name: String, data: ByteArray, extra: ByteArray?, stored: Boolean = false) {
                val entry = ZipEntry(name)
                if (stored) {
                    entry.method = ZipEntry.STORED
                    entry.size = data.size.toLong()
                    entry.crc = java.util.zip.CRC32().apply { update(data) }.value
                }
                if (extra != null) entry.extra = extra
                zip.putNextEntry(entry)
                zip.write(data)
                zip.closeEntry()
            }
            put("!app/!Run", "Run <Obey\$Dir>.!RunImage".encodeToByteArray(), acorn(0xFFFFEB12.toInt(), 0x34567890, 0x13))
            put("!app/!RunImage", ByteArray(3000) { (it % 7).toByte() }, acorn(0xFFFFF812.toInt(), 0x34567890, 0x03))
            put("printers/ibm/4019.17", "printer".encodeToByteArray(), acorn(0x9000, 0x9004, 0x01), stored = true)
            put("Plain", "no field".encodeToByteArray(), null)
        }
        return bytes.toByteArray()
    }

    @Test
    fun readsTypesDatesAndDirectories() {
        val file = File(createTempDirectory("arcslop").toFile(), "apps.zip")
        file.writeBytes(sparkZip())
        val root = RiscOsZip.read(file)
        assertEquals("apps", root.name)
        val app = assertIs<AdfsDirectory>(root["!app"])
        val run = assertIs<AdfsFile>(app["!Run"])
        assertEquals(0xFEB, run.type)
        assertEquals(0x34567890, run.exec)
        assertEquals(Adfs.READ or Adfs.WRITE, run.attributes)
        assertEquals(Adfs.TYPE_ABSOLUTE, assertIs<AdfsFile>(app["!RunImage"]).type)
        assertContentEquals(ByteArray(3000) { (it % 7).toByte() }, assertIs<AdfsFile>(app["!RunImage"]).data)
        val printer = assertIs<AdfsFile>(assertIs<AdfsDirectory>(assertIs<AdfsDirectory>(root["printers"])["ibm"])["4019/17"])
        assertEquals(0x9000, printer.load)
        assertNull(printer.type)
        assertEquals(Adfs.TYPE_DATA, assertIs<AdfsFile>(root["Plain"]).type)
    }

    @Test
    fun theFieldIsReadWhateverItsLengthSays() {
        val field = acorn(0x8000, 0x8004, 3, claimed = 24).copyOf(24)
        // Claims 24 bytes of data after the header, but only 20 follow.
        assertContentEquals(intArrayOf(0x8000, 0x8004, 3), RiscOsZip.acornField(field))
    }

    @Test
    fun aZipGoesOnAnEDisc() {
        val zip = File(createTempDirectory("arcslop").toFile(), "apps.zip")
        zip.writeBytes(sparkZip())
        val out = File(zip.parentFile, "apps.adf")
        runDevkit(listOf("--zip", zip.path, "--format", "E", "--title", "Apps", "-o", out.path)) {}
        val disc = Adfs.read(out.readBytes())
        assertEquals(AdfsFormat.E.imageSize, out.length().toInt())
        assertEquals("Apps", disc.name)
        assertEquals(listOf("!app", "Plain", "printers"), disc.root.entries.map { it.name })
    }
}
