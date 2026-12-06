// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.archimedes

import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** The RISC OS 3.11 ROM from the project's roms directory. */
fun loadRom(): ByteArray {
    val directory = System.getProperty("arcslop.romDirectory") ?: "roms"
    return File(directory, "riscos311.rom").readBytes()
}

/**
 * A fresh A310 with blank CMOS RAM, powered on with DELETE held so RISC OS
 * writes its default configuration, as a new machine needs.
 */
fun freshMachine(ramSize: Int = ArcMachine.A310_RAM): ArcMachine {
    val machine = ArcMachine(loadRom(), ramSize)
    machine.keyboard.press(ArcKey.DELETE)
    return machine
}

/** Run [seconds], letting go of DELETE after the first two. */
fun ArcMachine.boot(seconds: Double) {
    runForSeconds(minOf(seconds, 2.0))
    keyboard.release(ArcKey.DELETE)
    keyboardChanged()
    if (seconds > 2.0) runForSeconds(seconds - 2.0)
}

fun ArcMachine.savePicture(name: String): File {
    val image = BufferedImage(vidc.frameWidth, vidc.frameHeight, BufferedImage.TYPE_INT_RGB)
    image.setRGB(0, 0, vidc.frameWidth, vidc.frameHeight, vidc.pixels, 0, Vidc.WIDTH)
    val file = File("build/test-frames/$name.png")
    file.parentFile.mkdirs()
    ImageIO.write(image, "png", file)
    return file
}

/** Press and release [key] (with [shift]), giving RISC OS time to see each. */
fun ArcMachine.tap(key: ArcKey, shift: Boolean = false) {
    if (shift) keyboard.press(ArcKey.SHIFT)
    keyboard.press(key)
    keyboardChanged()
    runForSeconds(0.04)
    keyboard.release(key)
    if (shift) keyboard.release(ArcKey.SHIFT)
    keyboardChanged()
    runForSeconds(0.04)
}

/** Type [text] as [Typist] does: printable ASCII and `£`, with `\n` for RETURN. */
fun ArcMachine.type(text: String) {
    val typist = Typist()
    val skipped = typist.enqueue(text)
    require(skipped.isEmpty()) { "Can't type ${skipped.joinToString()}" }
    while (typist.busy) {
        typist.update(this)
        runForTicks(ArcClock.TICKS_PER_SECOND / 1000L)
    }
    runForSeconds(0.04)
}
