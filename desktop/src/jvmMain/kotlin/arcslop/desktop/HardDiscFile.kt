// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.desktop

import arcslop.archimedes.HardDisc
import arcslop.devkit.AdfsHardDisc
import java.io.File
import java.io.IOException

/** Hard disc images on the host: plain sectors, as [HardDisc] takes them. */
object HardDiscFile {
    /**
     * The hard disc in [file]; if there is no such file, a blank 20MB disc,
     * formatted as RISC OS formats one, is written there first.
     *
     * @throws IOException if it can't be read or made, or isn't a hard disc image.
     */
    fun load(file: File): HardDisc {
        if (!file.exists()) {
            file.absoluteFile.parentFile?.mkdirs()
            file.writeBytes(AdfsHardDisc.blank())
        }
        val bytes = file.readBytes()
        return try {
            HardDisc(bytes)
        } catch (e: IllegalArgumentException) {
            throw IOException("${file.path}: ${e.message}")
        }
    }
}
