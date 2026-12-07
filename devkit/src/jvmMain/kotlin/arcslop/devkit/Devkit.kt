// SPDX-FileCopyrightText: 2026 The Beebslop contributors
// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.devkit

import java.io.File
import kotlin.system.exitProcess

/** A source file that can't be built. The message names the file and line: `hello.asm:12: No such label: loop`. */
class BuildError(message: String) : Exception(message)

/** A built file for the disc, and the labels, for machine code. */
class Program(val file: AdfsFile, val symbols: Map<String, Int> = emptyMap()) {
    /** What to type at the `*` prompt to run it from drive 0. */
    val runCommand: String get() = "Run ADFS::0.$.${file.name}"

    val isBasic: Boolean get() = file.type == Adfs.TYPE_BASIC
}

/**
 * Builds files from disk for an ADFS disc: `.bas` for BBC BASIC V, `.asm`
 * for the ARM assembler. Other files go on as they are: `NAME,xxx` gets file
 * type xxx (hex), as RISC OS names files on other systems; `.txt` is Text;
 * anything else is Data.
 */
object Devkit {
    val SOURCE_EXTENSIONS = setOf("bas", "asm")

    /**
     * Builds [source]. [name] is its name on disc, by default the file's name
     * cut to 10 characters; [exec] is where machine code starts, a label or a
     * hex address, by default its first byte. Code that loads and starts at
     * &8000 is an Absolute file, which RISC OS runs as an application; other
     * code keeps its load and execution addresses.
     *
     * @throws BuildError if it can't be built.
     */
    fun build(source: File, name: String = discName(source), exec: String? = null, time: Long = now()): Program {
        try {
            Adfs.checkName(name)
        } catch (e: IllegalArgumentException) {
            throw BuildError("${source.name}: ${e.message}; give another with --name")
        }
        val bytes = try {
            source.readBytes()
        } catch (e: java.io.IOException) {
            throw BuildError("Can't read ${source.path}: ${e.message}")
        }
        val extension = source.extension.lowercase()
        if (exec != null && extension != "asm") throw BuildError("${source.name}: only machine code has an exec address")
        try {
            return when {
                extension == "bas" -> Program(Adfs.typedFile(name, Adfs.TYPE_BASIC, BasicTokeniser.tokenise(text(bytes)), time))
                extension == "asm" -> {
                    val assembly = Assembler.assemble(text(bytes))
                    val start = if (exec == null) assembly.start else assembly.symbols[exec] ?: hexAddress(exec)
                        ?: throw BuildError("--exec $exec: no such label or address in ${source.name}")
                    val file = if (assembly.start == Assembler.DEFAULT_START && start == Assembler.DEFAULT_START) {
                        Adfs.typedFile(name, Adfs.TYPE_ABSOLUTE, assembly.code, time)
                    } else {
                        AdfsFile(name, assembly.start, start, assembly.code)
                    }
                    Program(file, assembly.symbols)
                }
                TYPED.matches(source.name) -> {
                    val type = source.name.substringAfterLast(',').toInt(16)
                    Program(Adfs.typedFile(name, type, bytes, time))
                }
                extension == "txt" -> Program(Adfs.typedFile(name, Adfs.TYPE_TEXT, bytes, time))
                else -> Program(Adfs.typedFile(name, Adfs.TYPE_DATA, bytes, time))
            }
        } catch (e: SourceError) {
            throw BuildError("${source.path}:${e.line}: ${e.reason}")
        } catch (e: IllegalArgumentException) {
            throw BuildError("${source.path}: ${e.message}")
        }
    }

    /** The name [source] gets on disc: its file name, without the extension or `,xxx` type, cut to 10 characters. */
    fun discName(source: File): String {
        val base = if (TYPED.matches(source.name)) source.name.substringBeforeLast(',') else source.nameWithoutExtension
        return base.take(Adfs.MAX_NAME_LENGTH)
    }

    /**
     * A disc image named [discName] holding [programs] and [entries] in its
     * root directory: `.adl` for [AdfsFormat.L], `.adf` for [AdfsFormat.E].
     */
    fun disc(
        programs: List<Program>,
        discName: String = "Arcslop",
        bootOption: Int = 0,
        format: AdfsFormat = AdfsFormat.L,
        entries: List<AdfsEntry> = emptyList(),
    ): ByteArray {
        val all = programs.map { it.file } + entries
        val names = all.groupBy { it.name.lowercase() }.values.firstOrNull { it.size > 1 }
        if (names != null) throw BuildError("Two files would be called ${names[0].name} on the disc: rename one, or use --name")
        return try {
            Adfs.write(AdfsDisc(discName, AdfsDirectory(discName, all), bootOption), format)
        } catch (e: IllegalArgumentException) {
            throw BuildError(e.message ?: "Can't make the disc")
        }
    }

    /** `8000`, `&8000`, `$8000` or `0x8000`, or null. */
    fun hexAddress(text: String): Int? =
        text.removePrefix("&").removePrefix("$").removePrefix("0x").toIntOrNull(16)?.takeIf { it in 0..0x3FFFFFF }

    private fun text(bytes: ByteArray): String = String(bytes, Charsets.ISO_8859_1)

    private fun now(): Long = Adfs.riscOsTime(System.currentTimeMillis())

    private val TYPED = Regex(""".+,[0-9A-Fa-f]{3}""")
}

const val DEVKIT_USAGE = """Usage: devkit [options] FILE...
Builds BBC BASIC V (.bas) and ARM assembler (.asm) sources onto an ADFS disc
image, each in the root directory, named after its file and cut to 10
characters: hello.bas is hello. Other files go on as they are: NAME,xxx gets
file type xxx, .txt is Text and anything else Data.
  -o FILE         The disc image to write (default: the first file's name, with
                  .adl or .adf for the format)
  --format F      L: 640K, old map, .adl (the default); E: 800K, new map, .adf
  --zip FILE      Put the contents of a zip made on RISC OS (such as by SparkFS)
                  on the disc, keeping file types, dates and directories
  --name NAME     The name on disc, up to 10 characters (one file only)
  --exec ADDR     Where machine code starts: a label or hex address (one source
                  only; default: its first byte)
  --title NAME    The disc's name (default: Arcslop)
  --boot N        The boot option, as *Opt 4,N (default: 0)
  --symbols       Print the labels and constants of each assembled source
  --all DIR       Put every source in DIR on one disc (default -o: DIR/build/programs.adl)
  --list FILE     List the files on a disc image"""

fun main(args: Array<String>) {
    try {
        runDevkit(args.toList())
    } catch (e: BuildError) {
        System.err.println(e.message)
        exitProcess(1)
    } catch (e: IllegalArgumentException) {
        System.err.println(e.message)
        System.err.println(DEVKIT_USAGE)
        exitProcess(2)
    }
}

/** The command line, without exiting; for tests. */
fun runDevkit(args: List<String>, out: (String) -> Unit = ::println) {
    val files = mutableListOf<File>()
    var output: File? = null
    var name: String? = null
    var exec: String? = null
    var title = "Arcslop"
    var boot = 0
    var symbols = false
    var all: File? = null
    var format = AdfsFormat.L
    val zips = mutableListOf<File>()
    var i = 0
    fun value(): String = args.getOrNull(++i) ?: throw IllegalArgumentException("${args[i - 1]} needs a value")
    while (i < args.size) {
        when (val arg = args[i]) {
            "-o" -> output = File(value())
            "--name" -> name = value()
            "--exec" -> exec = value()
            "--title" -> title = value()
            "--boot" -> boot = value().toIntOrNull()?.takeIf { it in 0..3 } ?: throw IllegalArgumentException("--boot is 0 to 3")
            "--symbols" -> symbols = true
            "--all" -> all = File(value())
            "--format" -> {
                val text = value()
                format = AdfsFormat.entries.firstOrNull { it.name.equals(text, ignoreCase = true) }
                    ?: throw IllegalArgumentException("--format is L or E")
            }
            "--zip" -> zips += File(value())
            "--list" -> { list(File(value()), out); return }
            "--help", "-h" -> { out(DEVKIT_USAGE); return }
            else -> if (arg.startsWith("-")) throw IllegalArgumentException("Unknown option: $arg") else files += File(arg)
        }
        i++
    }

    fun report(source: File, program: Program) {
        if (!symbols || program.symbols.isEmpty()) return
        out("${source.name}:")
        for ((label, value) in program.symbols.entries.sortedBy { it.value }) {
            out("  %-20s &%X".format(label, value))
        }
    }

    all?.let { directory ->
        if (files.isNotEmpty() || name != null || exec != null) {
            throw IllegalArgumentException("--all builds a whole directory: no files, --name or --exec with it")
        }
        files += directory.listFiles { file -> file.isFile && file.extension.lowercase() in Devkit.SOURCE_EXTENSIONS }
            ?.sortedBy { it.name }
            ?: throw BuildError("No directory ${directory.path}")
        if (files.isEmpty()) throw BuildError("No .bas or .asm sources in ${directory.path}")
        if (output == null) output = File(directory, "build/programs.adl")
    }

    if (files.isEmpty() && zips.isEmpty()) throw IllegalArgumentException("No files")
    if (files.size > 1 && (name != null || exec != null)) {
        throw IllegalArgumentException("--name and --exec go with a single file")
    }
    val programs = files.map { file ->
        Devkit.build(file, name ?: Devkit.discName(file), exec).also { report(file, it) }
    }
    val first = files.firstOrNull() ?: zips[0]
    val disc = output ?: File(first.parentFile, first.nameWithoutExtension + "." + format.extension)
    // A zip's contents go in the root, as on the disc it was made from.
    val unzipped = zips.flatMap { RiscOsZip.read(it).entries }
    disc.absoluteFile.parentFile?.mkdirs()
    disc.writeBytes(Devkit.disc(programs, Adfs.checkName(title), boot, format, unzipped))
    val contents = programs.map { describe(it.file) } + unzipped.map { if (it is AdfsDirectory) it.name + "/" else describe(it as AdfsFile) }
    out("Wrote ${disc.path}: " + contents.joinToString(", "))
}

private fun list(image: File, out: (String) -> Unit) {
    val disc = try {
        Adfs.read(image.readBytes())
    } catch (e: IllegalArgumentException) {
        throw BuildError("${image.path}: ${e.message}")
    }
    out("${disc.name} (boot option ${disc.bootOption})")
    fun walk(directory: AdfsDirectory, path: String) {
        for (entry in directory.entries) {
            when (entry) {
                is AdfsDirectory -> {
                    out("  $path${entry.name}/")
                    walk(entry, "$path${entry.name}.")
                }
                is AdfsFile -> out("  $path${describe(entry)}")
            }
        }
    }
    walk(disc.root, "")
}

private fun describe(file: AdfsFile): String {
    val type = file.type
    return when (type) {
        null -> "${file.name} (&%X-&%X, exec &%X)".format(file.load, file.load + file.data.size - 1, file.exec)
        Adfs.TYPE_BASIC -> "${file.name} (BASIC, ${file.data.size} bytes)"
        Adfs.TYPE_ABSOLUTE -> "${file.name} (Absolute, ${file.data.size} bytes at &8000)"
        else -> "${file.name} (type &%03X, ${file.data.size} bytes)".format(type)
    }
}
