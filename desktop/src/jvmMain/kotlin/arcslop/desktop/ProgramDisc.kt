// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.desktop

import arcslop.archimedes.FloppyDisc
import arcslop.devkit.Devkit
import arcslop.devkit.Program
import java.io.File

/**
 * Discs for the drives from files on the host: a disc image as it is, or a
 * BASIC (`.bas`) or assembler (`.asm`) source built by the devkit onto a
 * fresh disc of its own.
 */
object ProgramDisc {
    class Built(val disc: FloppyDisc, val program: Program)

    fun isSource(file: File): Boolean = file.extension.lowercase() in Devkit.SOURCE_EXTENSIONS

    /** Builds [file] onto a disc. @throws arcslop.devkit.BuildError if it can't be built. */
    fun build(file: File): Built {
        val program = Devkit.build(file)
        return Built(FloppyDisc.fromImage(Devkit.disc(listOf(program))), program)
    }

    /** The disc for [file]: built if it is a source, else read as an image. */
    fun load(file: File): FloppyDisc = if (isSource(file)) build(file).disc else FloppyDisc.fromImage(file.readBytes())
}
