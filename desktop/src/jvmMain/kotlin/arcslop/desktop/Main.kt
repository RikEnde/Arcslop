// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.desktop

import arcslop.archimedes.ArcClock
import arcslop.archimedes.ArcKey
import arcslop.archimedes.ArcMachine
import arcslop.archimedes.ArcModel
import arcslop.archimedes.Cmos
import arcslop.archimedes.HardDisc
import arcslop.devkit.AdfsHardDisc
import arcslop.archimedes.Memc
import arcslop.archimedes.Typist
import arcslop.devkit.BuildError
import arcslop.devkit.Program
import arcslop.cpu.Debugger
import arcslop.cpu.Disassembler
import arcslop.debugger.DebugSession
import arcslop.devkit.Devkit
import arcslop.devkit.Swis
import java.awt.GraphicsEnvironment
import java.awt.image.BufferedImage
import java.io.File
import java.io.IOException
import javax.imageio.ImageIO
import javax.swing.JOptionPane
import javax.swing.SwingUtilities
import javax.swing.UIManager
import kotlin.system.exitProcess

const val USAGE = """Usage: arcslop [options]
  --roms DIR          Directory with riscos311.rom (default: built in)
  --model NAME        A305, A310, A3000, A410/1, A420/1, A440 or A440/1
                      (default: A440/1, with a 20MB hard disc)
  --ram SIZE          512K, 1M, 2M or 4M, in place of the model's own
  --hd FILE           The hard disc image for drive :4 (default:
                      ~/.arcslop/harddisc4.hdf, made blank if missing; without
                      a window, a blank disc unless this is given)
  --cmos FILE         Where the CMOS RAM is kept (default: ~/.arcslop/cmos.bin);
                      a missing file starts with RISC OS's defaults
  --scale N           Window size: 1, 1.5 or 2; 1 is 832 x 576 (default: 1)
  --disc FILE         Put an ADFS disc image (.adf, .adl) in drive 0; a BASIC
                      (.bas) or assembler (.asm) source is built onto a disc first
  --disc1 FILE        Put an ADFS disc image or source in drive 1
  --run FILE          Build FILE onto a disc in drive 0 as --disc does, then at the
                      desktop open the command line (F12) and run its program
  --type TEXT         At the desktop, open the command line (F12) and type TEXT;
                      \n starts a new line
  --screenshot FILE   Run without a window, save a PNG of the picture, then exit
  --seconds N         Seconds to run before the screenshot or listing (default: 25;
                      with --break and --run or --type, 10 more after the typing)
  --disassemble A-B   Run without a window, then list the code from hex address A to B
  --break ADDR        Stop at ADDR and open the debugger; repeat for more. ADDR is
                      hex, or a label in the --run program; with --run or --type
                      it is set once the command line opens. Without a window
                      (with --disassemble or --screenshot), the run ends there
                      and the registers are printed
  --no-sound          Run without sound"""

data class Options(
    /** Null means the ROM built into the jar. */
    val romDirectory: File? = null,
    val model: ArcModel = ArcModel.DEFAULT,
    /** RAM in place of the model's, or null. */
    val ramSize: Int? = null,
    val hardDiscFile: File? = File(System.getProperty("user.home"), ".arcslop/harddisc4.hdf"),
    /** True if --hd was given: a headless run only uses and saves the file then. */
    val hardDiscGiven: Boolean = false,
    val cmosFile: File? = File(System.getProperty("user.home"), ".arcslop/cmos.bin"),
    val scale: Double = 1.0,
    val discs: List<File?> = listOf(null, null),
    val screenshot: File? = null,
    val seconds: Double = 25.0,
    val disassemble: IntRange? = null,
    val sound: Boolean = true,
    /** A source to build onto a disc in drive 0 and run, or null. */
    val run: File? = null,
    /** Text to type at the command line once the desktop is up, or null. */
    val typeText: String? = null,
    /** Where to stop, as given: hex addresses or labels in the --run program. */
    val breakpoints: List<String> = emptyList(),
    /** True if --cmos was given; a headless run only saves the CMOS RAM then. */
    val cmosGiven: Boolean = false,
) {
    val headless: Boolean get() = screenshot != null || disassemble != null

    /** A hard disc for drive :4: on a model that has one fitted, or any with the controller when --hd is given. */
    val hasHardDisc: Boolean get() = model.hardDisc || (model.hardDiscController && hardDiscGiven)

    companion object {
        fun parse(args: Array<String>): Options {
            var options = Options()
            var i = 0
            fun value(): String = args.getOrNull(++i) ?: throw IllegalArgumentException("${args[i - 1]} needs a value")
            while (i < args.size) {
                options = when (val arg = args[i]) {
                    "--roms" -> options.copy(romDirectory = File(value()))
                    "--model" -> options.copy(model = value().let { name ->
                        ArcModel.named(name) ?: throw IllegalArgumentException(
                            "--model must be one of " + ArcModel.entries.joinToString(", ") { it.title },
                        )
                    })
                    "--hd" -> options.copy(hardDiscFile = File(value()), hardDiscGiven = true)
                    "--ram" -> options.copy(ramSize = when (value().uppercase()) {
                        "512K", "512" -> 0x80000
                        "1M", "1" -> 0x100000
                        "2M", "2" -> 0x200000
                        "4M", "4" -> 0x400000
                        else -> throw IllegalArgumentException("--ram must be 512K, 1M, 2M or 4M")
                    })
                    "--cmos" -> options.copy(cmosFile = File(value()), cmosGiven = true)
                    "--scale" -> options.copy(scale = value().toDoubleOrNull()?.takeIf { it in 0.5..3.0 }
                        ?: throw IllegalArgumentException("--scale must be 1, 1.5 or 2"))
                    "--disc" -> options.copy(discs = listOf(File(value()), options.discs[1]))
                    "--disc1" -> options.copy(discs = listOf(options.discs[0], File(value())))
                    "--screenshot" -> options.copy(screenshot = File(value()))
                    "--seconds" -> options.copy(seconds = value().toDoubleOrNull()?.takeIf { it > 0 }
                        ?: throw IllegalArgumentException("--seconds must be a positive number"))
                    "--disassemble" -> options.copy(disassemble = parseRange(value()))
                    "--no-sound" -> options.copy(sound = false)
                    "--run" -> options.copy(run = File(value()))
                    "--type" -> options.copy(typeText = value().replace("\\n", "\n"))
                    "--break" -> options.copy(breakpoints = options.breakpoints + value())
                    "--help", "-h" -> {
                        println(USAGE)
                        exitProcess(0)
                    }
                    else -> throw IllegalArgumentException("Unknown option: $arg")
                }
                i++
            }
            if (options.run != null && (options.discs[0] != null || options.typeText != null)) {
                throw IllegalArgumentException("--run puts in its own disc and types its own command: no --disc or --type with it")
            }
            return options
        }

        /** A hex address such as `3800000`, `&3800000` or `0x3800000`, or null. */
        private fun address(text: String): Int? =
            text.trim().removePrefix("&").removePrefix("$").removePrefix("0x")
                .toIntOrNull(16)?.takeIf { it in 0..0x3FFFFFF }

        private fun parseRange(text: String): IntRange {
            val parts = text.split("-")
            val start = address(parts[0])
            val end = if (parts.size == 2) address(parts[1]) else start.takeIf { parts.size == 1 }
            if (start == null || end == null || end < start) {
                throw IllegalArgumentException("--disassemble needs hex addresses START-END, as in 3800000-3800040")
            }
            return start..end
        }
    }
}

/**
 * The OS ROM (© Acorn): RISC OS 3.11, 2 MiB. The build copies
 * roms/riscos311.rom into the jar; --roms DIR reads it from a directory.
 */
class Roms(val os: ByteArray) {
    /**
     * A machine of [model], with [ramSize] in place of its own if given. A
     * model with a hard disc fitted starts with one configured: blank CMOS
     * RAM gets RISC OS's defaults with it, and CMOS RAM from a machine without
     * one gets it added. A model without the controller has any configured
     * hard discs taken out, so that it shows no drive :4.
     */
    fun newMachine(model: ArcModel, ramSize: Int?, cmos: ByteArray?): ArcMachine {
        var data = cmos
        if (model.hardDisc) {
            val fresh = data == null || data.drop(0x10).all { it == 0.toByte() }
            data = if (fresh) Cmos.defaults(os, model) else data!!
            if (Cmos.hardDiscs(data) == 0) data = Cmos.withHardDiscs(data, 1)
        } else if (!model.hardDiscController && data != null && Cmos.isValid(data) && Cmos.hardDiscs(data) > 0) {
            data = Cmos.withHardDiscs(data, 0)
        }
        return ArcMachine(os, ramSize ?: model.ramSize, data, model.hardDiscController)
    }

    companion object {
        const val NAME = "riscos311.rom"
        private const val RESOURCES = "/arcslop/roms/"

        fun load(directory: File?): Roms {
            val bytes = if (directory == null) {
                val stream = Roms::class.java.getResourceAsStream(RESOURCES + NAME)
                    ?: throw IOException("The built-in $NAME is missing from the jar")
                stream.use { it.readBytes() }
            } else {
                val file = File(directory, NAME)
                if (!file.isFile) throw IOException("Missing ${file.absolutePath}")
                if (file.length() > Memc.ROM_SIZE) throw IOException("${file.absolutePath} is larger than 2 MiB")
                file.readBytes()
            }
            if (bytes.size !in listOf(0x80000, 0x100000, 0x200000)) {
                throw IOException("The ROM must be 512 KiB, 1 MiB or 2 MiB, not ${bytes.size} bytes")
            }
            return Roms(bytes)
        }
    }
}

/** Where Run Program starts browsing: programs/ here, or the disc directory. */
fun defaultProgramDirectory(): File = File("programs").takeIf { it.isDirectory }?.absoluteFile ?: defaultDiscDirectory()

/** Where Insert Disc starts browsing: discs/ here, or beside the jar. */
fun defaultDiscDirectory(): File {
    val here = File("discs")
    if (here.isDirectory) return here.absoluteFile
    val jar = runCatching { File(Roms::class.java.protectionDomain.codeSource.location.toURI()).parentFile }.getOrNull()
    val beside = jar?.let { File(it, "discs") }
    return if (beside?.isDirectory == true) beside else File(".").absoluteFile
}

/**
 * The addresses of [breakpoints], hex or labels in [labels] (a label wins
 * where a name could be either).
 * @throws IllegalArgumentException for one that is neither.
 */
fun resolveBreakpoints(breakpoints: List<String>, labels: Map<String, Int>): List<Int> = breakpoints.map { text ->
    labels[text] ?: Devkit.hexAddress(text)
        ?: throw IllegalArgumentException("--break $text: not a hex address" + if (labels.isEmpty()) "" else " or a label in the program")
}

/** Names the debugger gives addresses: the hardware vectors, the chips, and [program]'s labels. */
fun debuggerLabels(program: Map<String, Int> = emptyMap()): Map<Int, String> =
    ARC_LABELS + program.entries.associate { (name, address) -> address to name }

private val ARC_LABELS = mapOf(
    0x00 to "ResetVector", 0x04 to "UndefinedVector", 0x08 to "SwiVector", 0x0C to "PrefetchAbortVector",
    0x10 to "DataAbortVector", 0x14 to "AddressExceptionVector", 0x18 to "IrqVector", 0x1C to "FiqVector",
    Memc.IOC_BASE to "IOC", Memc.VIDC_BASE to "VIDC", Memc.MEMC_REGISTERS to "MEMC", Memc.ROM_HIGH to "ROM",
)

/** How long a headless run with `--break` runs on after typing its command, at least. */
const val BREAK_WAIT_TICKS = 10L * ArcClock.TICKS_PER_SECOND

/** How long after power-on the desktop is ready for the command line, with time to spare. */
const val DESKTOP_TICKS = 22L * ArcClock.TICKS_PER_SECOND

/** What to type for [options]' `--run` or `--type` once the desktop is up, or null. */
fun commandText(options: Options, program: Program?): String? = when {
    program != null -> program.runCommand + "\n"
    else -> options.typeText
}

/**
 * Queue F12 and [text] on [typist], to start once the machine has run
 * [DESKTOP_TICKS]; [opened] runs when the command line is open, before the
 * typing.
 */
fun typeAtCommandLine(typist: Typist, machine: ArcMachine, text: String, opened: ((ArcMachine) -> Unit)? = null) {
    typist.enqueueKeys(listOf(ArcKey.F12), delayTicks = maxOf(1L, DESKTOP_TICKS - machine.clock.ticks))
    typist.enqueueWait(ArcClock.TICKS_PER_SECOND / 2L)
    if (opened != null) typist.enqueueAction(opened)
    typist.enqueue(text)
}

/**
 * Builds a machine and runs it for [Options.seconds] as fast as it can, with
 * the discs from [options], typing what `--run` or `--type` asks for (and
 * running on until it is typed). Blank CMOS RAM gets RISC OS's defaults, as
 * in the window. Disc changes are not saved.
 */
fun runHeadless(roms: Roms, options: Options): ArcMachine = runHeadlessToBreakpoint(roms, options).machine

/**
 * The machine after [runHeadlessToBreakpoint], why it stopped early, if it
 * did, and names for addresses, with the `--run` program's labels.
 */
class HeadlessRun(val machine: ArcMachine, val stop: String?, val labels: Map<Int, String>)

/**
 * [runHeadless], ending early when the CPU is about to execute one of
 * [Options.breakpoints], which are set as the window sets them.
 */
fun runHeadlessToBreakpoint(roms: Roms, options: Options): HeadlessRun {
    val cmos = options.cmosFile?.takeIf { options.cmosGiven && it.isFile }?.readBytes()
    val machine = roms.newMachine(options.model, options.ramSize, cmos)
    machine.cmos.time = Emulator::hostTime
    if (options.hasHardDisc) {
        val file = options.hardDiscFile?.takeIf { options.hardDiscGiven }
        machine.hdc?.drives?.set(0, if (file != null) HardDiscFile.load(file) else HardDisc(AdfsHardDisc.blank()))
    }
    for ((drive, file) in options.discs.withIndex()) {
        if (file != null) machine.fdc.drives[drive] = ProgramDisc.load(file)
    }
    val built = options.run?.let { ProgramDisc.build(it) }
    if (built != null) machine.fdc.drives[0] = built.disc
    val typist = Typist()
    val breakpoints = resolveBreakpoints(options.breakpoints, built?.labels ?: emptyMap())
    val debugger = Debugger(machine.memc::peekWord)
    val command = commandText(options, built?.program)
    if (command != null) {
        typeAtCommandLine(typist, machine, command) { for (address in breakpoints) debugger.setBreakpoint(address) }
    } else {
        for (address in breakpoints) debugger.setBreakpoint(address)
    }
    val fresh = machine.cmos.data.drop(0x10).all { it == 0.toByte() }
    if (fresh) machine.keyboard.press(ArcKey.DELETE)
    var end = (options.seconds * ArcClock.TICKS_PER_SECOND).toLong()
    var typed = false
    val cpu = machine.cpu
    var stop: String? = null
    while (machine.clock.ticks < end || typist.busy) {
        typist.update(machine)
        // A breakpoint in a program just typed needs time for it to load and run.
        if (!typed && !typist.busy && breakpoints.isNotEmpty() && command != null) {
            typed = true
            end = maxOf(end, machine.clock.ticks + BREAK_WAIT_TICKS)
        }
        val finished = Emulator.runFrame(machine, Emulator.Frame(machine.clock.ticks), { debugger.active && debugger.shouldStop(cpu) })
        if (!finished) {
            stop = DebugSession.describeStop(debugger.stopReason, cpu)
            break
        }
        if (fresh && machine.clock.ticks > 3 * ArcClock.TICKS_PER_SECOND && machine.keyboard.isHeld(ArcKey.DELETE)) {
            machine.keyboard.release(ArcKey.DELETE)
            machine.keyboardChanged()
        }
    }
    if (options.cmosGiven) options.cmosFile?.let {
        it.absoluteFile.parentFile?.mkdirs()
        it.writeBytes(machine.cmos.data)
    }
    val hardDisc = machine.hdc?.drives?.get(0)
    if (options.hardDiscGiven && hardDisc != null && hardDisc.changes > 0) options.hardDiscFile?.writeBytes(hardDisc.data)
    return HeadlessRun(machine, stop, debuggerLabels(built?.labels ?: emptyMap()))
}

/** Writes [machine]'s picture to [file] as a PNG. */
fun saveScreenshot(machine: ArcMachine, file: File) {
    val vidc = machine.vidc
    val image = BufferedImage(vidc.frameWidth, vidc.frameHeight, BufferedImage.TYPE_INT_RGB)
    image.setRGB(0, 0, vidc.frameWidth, vidc.frameHeight, vidc.pixels, 0, arcslop.archimedes.Vidc.WIDTH)
    file.absoluteFile.parentFile?.mkdirs()
    ImageIO.write(image, "png", file)
}

fun useSystemLookAndFeel() {
    if (GraphicsEnvironment.isHeadless()) return
    try {
        UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName())
    } catch (e: Exception) {
        System.err.println("Keeping Swing's own look: ${e.message}")
    }
}

fun main(args: Array<String>) {
    System.setProperty("apple.awt.application.name", "Arcslop")
    System.setProperty("apple.laf.useScreenMenuBar", "true")
    useSystemLookAndFeel()
    val options = try {
        Options.parse(args)
    } catch (e: IllegalArgumentException) {
        System.err.println(e.message)
        System.err.println(USAGE)
        exitProcess(2)
    }
    val roms = try {
        Roms.load(options.romDirectory)
    } catch (e: IOException) {
        val message = "${e.message}\n\nArcslop needs RISC OS 3.11 as ${Roms.NAME}: pass --roms DIR with the 2 MiB image."
        System.err.println(message)
        if (!options.headless && !GraphicsEnvironment.isHeadless()) {
            JOptionPane.showMessageDialog(null, message, "Arcslop", JOptionPane.ERROR_MESSAGE)
        }
        exitProcess(1)
    }
    if (options.headless) {
        val run = try {
            runHeadlessToBreakpoint(roms, options)
        } catch (e: IllegalArgumentException) {
            System.err.println(e.message)
            exitProcess(2)
        } catch (e: BuildError) {
            System.err.println(e.message)
            exitProcess(1)
        } catch (e: Exception) {
            System.err.println("Couldn't run: ${e.message}")
            exitProcess(1)
        }
        val machine = run.machine
        if (options.breakpoints.isNotEmpty()) {
            println(run.stop ?: "No breakpoint reached in ${options.seconds} seconds")
        }
        if (options.disassemble != null || options.breakpoints.isNotEmpty()) println(machine.cpu.state().summary)
        options.disassemble?.let {
            val labels = run.labels
            println(Disassembler({ a -> machine.memc.peekWord(a) }, Swis::name) { labels[it] }.listing(it.first, it.last))
        }
        options.screenshot?.let {
            saveScreenshot(machine, it)
            println("Saved ${it.path}")
        }
        return
    }
    SwingUtilities.invokeLater { EmulatorWindow(roms, options).show() }
}
