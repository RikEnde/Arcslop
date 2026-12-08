// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.archimedes

/**
 * The ARM2 Archimedes models. They share the chips (ARM2 at 8 MHz, MEMC,
 * IOC, VIDC, the 1772 floppy controller) and differ in RAM, and in whether
 * the ST506 hard disc controller is on the main board and a drive fitted.
 *
 * Every model here has a MEMC1a: the first A305, A310 and A440 had the
 * MEMC1, which RISC OS 3 doesn't support, and which owners replaced to
 * upgrade. The A440's hard disc interface is modelled as the A440/1's.
 */
enum class ArcModel(
    val title: String,
    val ramSize: Int,
    /** The HD63463 hard disc controller, at `&32D0000`. */
    val hardDiscController: Boolean,
    /** A hard disc came fitted: drive :4 is there. */
    val hardDisc: Boolean,
) {
    A305("A305", 0x80000, false, false),
    A310("A310", 0x100000, false, false),
    A440("A440", 0x400000, true, true),
    A3000("A3000", 0x100000, false, false),
    A410_1("A410/1", 0x100000, true, false),
    A420_1("A420/1", 0x200000, true, true),
    A440_1("A440/1", 0x400000, true, true),
    ;

    companion object {
        val DEFAULT = A440_1

        /** The model called [name], as `A440/1`, `a440-1` or `440/1`; or null. */
        fun named(name: String): ArcModel? {
            fun key(text: String) = text.uppercase().removePrefix("A").replace('-', '/').replace('_', '/')
            return entries.firstOrNull { key(it.title) == key(name) }
        }
    }
}
