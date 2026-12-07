// SPDX-FileCopyrightText: 2026 The Beebslop contributors
// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.desktop

import java.io.File

/** Build-time entry point: writes the app icon file for jpackage. Usage: IconExport FILE.icns|ico|png */
fun main(args: Array<String>) {
    System.setProperty("java.awt.headless", "true")
    val path = args.singleOrNull() ?: error("Usage: IconExport FILE.icns|ico|png")
    AppIcon.writeFile(File(path))
}
