// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.desktop

import arcslop.archimedes.FloppyDisc
import arcslop.devkit.Adfs
import arcslop.devkit.Devkit
import arcslop.devkit.Program
import java.io.File

/**
 * Discs for the drives from files on the host: a disc image as it is, or a
 * BASIC (`.bas`) or assembler (`.asm`) source built by the devkit onto a
 * fresh disc of its own.
 */
object ProgramDisc {
    class Built(val disc: FloppyDisc, val program: Program) {
        /** The program's labels: its symbols that point into its code, for the debugger. */
        val labels: Map<String, Int>
            get() {
                val file = program.file
                // A typed file's load address holds its type and date; Absolute code runs at &8000.
                val start = when (file.type) {
                    null -> file.load
                    Adfs.TYPE_ABSOLUTE -> ABSOLUTE_START
                    else -> return emptyMap()
                }
                val code = start until start + file.data.size
                return program.symbols.filterValues { it in code }
            }
    }

    /** Where RISC OS loads and runs an Absolute file. */
    const val ABSOLUTE_START = 0x8000

    fun isSource(file: File): Boolean = file.extension.lowercase() in Devkit.SOURCE_EXTENSIONS

    /** Builds [file] onto a disc. @throws arcslop.devkit.BuildError if it can't be built. */
    fun build(file: File): Built {
        val program = Devkit.build(file)
        return Built(FloppyDisc.fromImage(Devkit.disc(listOf(program))), program)
    }

    /** The disc for [file]: built if it is a source, else read as an image. */
    fun load(file: File): FloppyDisc = if (isSource(file)) build(file).disc else FloppyDisc.fromImage(file.readBytes())
}
