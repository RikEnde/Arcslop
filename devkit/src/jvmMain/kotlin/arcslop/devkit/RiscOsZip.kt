// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.devkit

import java.io.File
import java.util.zip.Inflater

/**
 * Zip archives made on RISC OS (by SparkFS and the like), read as a
 * directory tree for a disc. Each entry's load and exec addresses (so its
 * file type and date) and attributes come from the Acorn extra field: ID
 * `0x4341`, then "ARC0", load, exec and attributes, a word each. Names swap
 * `.` and `/` back, as RISC OS names use `/` where other systems have `.`.
 * Entries without the field become Data files.
 *
 * Some archivers give the Acorn field a length longer than they wrote, which
 * Java's own zip reader refuses, so this reads the central directory itself.
 * It takes stored and deflated entries.
 */
object RiscOsZip {
    private const val ACORN_FIELD = 0x4341
    private const val END_SIGNATURE = 0x06054B50
    private const val CENTRAL_SIGNATURE = 0x02014B50
    private const val LOCAL_SIGNATURE = 0x04034B50
    private const val STORED = 0
    private const val DEFLATED = 8

    /** One entry: its path in the archive, its data, and the Acorn field's load, exec and attributes, if any. */
    internal class Entry(val path: String, val data: ByteArray, val acorn: IntArray?)

    /** The archive's contents, in a directory called [name]. @throws BuildError if it can't be read. */
    fun read(zip: File, name: String = zip.nameWithoutExtension.take(Adfs.MAX_NAME_LENGTH)): AdfsDirectory {
        val bytes = try {
            zip.readBytes()
        } catch (e: java.io.IOException) {
            throw BuildError("Can't read ${zip.path}: ${e.message}")
        }
        val entries = try {
            entries(bytes)
        } catch (e: IllegalArgumentException) {
            throw BuildError("${zip.path}: ${e.message}")
        }
        return tree(name, entries)
    }

    internal fun tree(name: String, entries: List<Entry>): AdfsDirectory {
        class Node(val label: String) {
            val files = mutableListOf<AdfsFile>()
            val directories = LinkedHashMap<String, Node>()
            fun toDirectory(): AdfsDirectory = AdfsDirectory(label, directories.values.map { it.toDirectory() } + files)
        }

        val root = Node(name)
        for (entry in entries) {
            val isDirectory = entry.path.endsWith("/")
            val parts = entry.path.trimEnd('/').split('/').map { riscOsName(it) }
            var node = root
            for (part in if (isDirectory) parts else parts.dropLast(1)) {
                node = node.directories.getOrPut(part.lowercase()) { Node(part) }
            }
            if (isDirectory) continue
            val acorn = entry.acorn
            node.files += if (acorn != null) {
                AdfsFile(parts.last(), acorn[0], acorn[1], entry.data, acorn[2] and 0x07)
            } else {
                Adfs.typedFile(parts.last(), Adfs.TYPE_DATA, entry.data)
            }
        }
        return root.toDirectory()
    }

    /** The entries of the zip archive in [bytes]. @throws IllegalArgumentException if it isn't one this can read. */
    internal fun entries(bytes: ByteArray): List<Entry> {
        fun int(at: Int, size: Int): Int {
            require(at >= 0 && at + size <= bytes.size) { "Not a zip file, or a broken one" }
            return Adfs.getInt(bytes, at, size)
        }
        // The end record is in the last 64K + 22 bytes, after any comment.
        val end = (bytes.size - 22 downTo maxOf(0, bytes.size - 22 - 0xFFFF)).firstOrNull { int(it, 4) == END_SIGNATURE }
            ?: throw IllegalArgumentException("Not a zip file")
        val count = int(end + 10, 2)
        var at = int(end + 16, 4)
        return List(count) {
            require(int(at, 4) == CENTRAL_SIGNATURE) { "A broken central directory" }
            val method = int(at + 10, 2)
            val compressed = int(at + 20, 4)
            val size = int(at + 24, 4)
            val nameLength = int(at + 28, 2)
            val extraLength = int(at + 30, 2)
            val commentLength = int(at + 32, 2)
            val local = int(at + 42, 4)
            val path = String(bytes, at + 46, nameLength, Charsets.ISO_8859_1)
            val extra = bytes.copyOfRange(at + 46 + nameLength, minOf(bytes.size, at + 46 + nameLength + extraLength))
            at += 46 + nameLength + extraLength + commentLength

            require(int(local, 4) == LOCAL_SIGNATURE) { "A broken entry: $path" }
            val dataAt = local + 30 + int(local + 26, 2) + int(local + 28, 2)
            require(dataAt + compressed <= bytes.size) { "$path runs off the end" }
            val data = when (method) {
                STORED -> bytes.copyOfRange(dataAt, dataAt + size)
                DEFLATED -> Inflater(true).run {
                    try {
                        setInput(bytes, dataAt, compressed)
                        val out = ByteArray(size)
                        var n = 0
                        while (n < size && !finished()) {
                            val got = inflate(out, n, size - n)
                            if (got == 0 && (needsInput() || needsDictionary())) break
                            n += got
                        }
                        require(n == size) { "$path is broken" }
                        out
                    } finally {
                        end()
                    }
                }
                else -> throw IllegalArgumentException("$path is compressed in a way this can't read (method $method)")
            }
            Entry(path, data, acornField(extra))
        }
    }

    /** A name from the archive as RISC OS has it: `.` and `/` swapped. */
    private fun riscOsName(name: String): String =
        name.map { when (it) { '.' -> '/'; '/' -> '.'; else -> it } }.joinToString("")

    /** Load, exec and attributes from an extra field block list, or null. Reads what is there, whatever the length says. */
    internal fun acornField(extra: ByteArray): IntArray? {
        var i = 0
        while (i + 4 <= extra.size) {
            val id = Adfs.getInt(extra, i, 2)
            val length = Adfs.getInt(extra, i + 2, 2)
            val start = i + 4
            if (id == ACORN_FIELD && start + 16 <= extra.size && extra.decodeToString(start, start + 4) == "ARC0") {
                return intArrayOf(Adfs.getInt(extra, start + 4, 4), Adfs.getInt(extra, start + 8, 4), Adfs.getInt(extra, start + 12, 4))
            }
            i = start + length
        }
        return null
    }
}
