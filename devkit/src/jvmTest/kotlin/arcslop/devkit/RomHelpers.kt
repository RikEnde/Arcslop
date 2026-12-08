// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.devkit

import arcslop.archimedes.ArcClock
import arcslop.archimedes.ArcKey
import arcslop.archimedes.ArcMachine
import arcslop.archimedes.ArcModel
import arcslop.archimedes.Typist
import arcslop.archimedes.Vidc
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** An A310 (or [model]) at the RISC OS desktop, with blank CMOS RAM set to its defaults (DELETE held at power-on). */
fun desktop(model: ArcModel = ArcModel.A310, setUp: (ArcMachine) -> Unit = {}): ArcMachine {
    val directory = System.getProperty("arcslop.romDirectory") ?: "roms"
    val machine = ArcMachine(File(directory, "riscos311.rom").readBytes(), model)
    setUp(machine)
    machine.keyboard.press(ArcKey.DELETE)
    machine.runForSeconds(2.0)
    machine.keyboard.release(ArcKey.DELETE)
    machine.keyboardChanged()
    machine.runForSeconds(18.0)
    return machine
}

/** At the desktop, F12 opens a command line; type [command] there. */
fun ArcMachine.command(command: String) {
    val typist = Typist()
    typist.enqueueKeys(listOf(ArcKey.F12))
    typist.enqueueWait(ArcClock.TICKS_PER_SECOND / 2L)
    typist.enqueue(command + "\n")
    type(typist)
}

/** Type [text], as `--type` does. */
fun ArcMachine.type(text: String) {
    val typist = Typist()
    require(typist.enqueue(text).isEmpty()) { "Can't type all of $text" }
    type(typist)
}

private fun ArcMachine.type(typist: Typist) {
    while (typist.busy) {
        typist.update(this)
        runForTicks(ArcClock.TICKS_PER_SECOND / 1000L)
    }
    runForSeconds(0.1)
}

/** [length] bytes of memory from logical [address], as the CPU sees it. */
fun ArcMachine.peekBytes(address: Int, length: Int): ByteArray =
    ByteArray(length) { (memc.peekWord((address + it) and 3.inv()) ushr (8 * ((address + it) and 3))).toByte() }

fun ArcMachine.savePicture(name: String): File {
    val image = BufferedImage(vidc.frameWidth, vidc.frameHeight, BufferedImage.TYPE_INT_RGB)
    image.setRGB(0, 0, vidc.frameWidth, vidc.frameHeight, vidc.pixels, 0, Vidc.WIDTH)
    val file = File("build/test-frames/$name.png")
    file.parentFile.mkdirs()
    ImageIO.write(image, "png", file)
    return file
}
