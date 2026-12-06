// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.devkit

/** A mistake in a source file, at [line] (from 1). The message reads `line 12: No such label: loop`. */
class SourceError(val line: Int, val reason: String) : Exception("line $line: $reason")
