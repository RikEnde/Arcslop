# Arcslop

An emulator of the Acorn Archimedes A305 and A310, the first ARM machines, in
Kotlin Multiplatform. It is built the same way as its siblings
[Elkslop](https://github.com/RikEnde/elkslop) (Acorn Electron) and Beebslop
(BBC Micro): a platform-free emulation core, a Swing desktop front end, and
headless tests that run the real ROM.

It runs RISC OS 3.11 to the desktop, reads and writes ADFS floppy discs, and
plays sound.

## Run it

```sh
./run.sh                               # open the emulator window
./run.sh --scale 2                     # a 1664 x 1152 window
./run.sh --disc mydisc.adf             # with a disc in drive 0
./run.sh --run programs/circles.bas    # build a BASIC source onto a disc and run it
./run.sh --run programs/hello.asm      # the same for ARM assembler
./run.sh --screenshot desktop.png      # no window: boot, save a PNG, exit
./run.sh --disassemble 3800000-3800040 # no window: boot, then list ARM code
./run.sh --help
```

`run.sh` builds `desktop/build/libs/arcslop.jar` with Gradle if needed, then
runs it. It needs a JDK 17 or newer: `$JAVA_HOME`, else `.tools/jdk`, else
`java` on the `PATH`. The ROM is built into the jar.

| Option | Meaning |
|---|---|
| `--roms DIR` | Directory with `riscos311.rom` (default: built in) |
| `--ram SIZE` | `512K` (A305), `1M` (A310), `2M` or `4M` (default: `1M`) |
| `--cmos FILE` | Where the CMOS RAM is kept (default: `~/.arcslop/cmos.bin`); a missing file starts with RISC OS's defaults |
| `--scale N` | Window size: 1, 1.5 or 2; 1 is 832 x 576 |
| `--disc FILE` | Put an ADFS disc image (`.adf`, `.adl`) in drive 0; a BASIC (`.bas`) or assembler (`.asm`) source is built onto a disc first |
| `--disc1 FILE` | Put an ADFS disc image or source in drive 1 |
| `--run FILE` | Build a source onto a disc in drive 0, then at the desktop open the command line and run it |
| `--type TEXT` | At the desktop, open the command line (F12) and type TEXT; `\n` starts a new line |
| `--screenshot FILE` | Run without a window, save a PNG of the picture, then exit |
| `--seconds N` | Seconds to run before the screenshot or listing (default: 25; longer if `--run` or `--type` is still typing) |
| `--disassemble A-B` | Run without a window, then list the code from hex address A to B |
| `--no-sound` | Run without sound |

Click the picture to give the mouse to the Archimedes: the left button is
SELECT, the right MENU and the middle ADJUST. Cmd+M (Ctrl+Shift+M off macOS)
gives it back. Keys are mapped by position on a UK layout; End is COPY, Pause
is BREAK and Option/Alt is ALT. F12 at the desktop opens a command line.

**Machine** has Pause, Reset, Power Cycle, Release Mouse and Sound; **Edit**
has Paste as Typing; **Disc** has Run Program (Cmd+R), which builds a source
and runs it as `--run` does, and inserts, makes, ejects, write-protects and
saves the discs in drives 0 and 1 (a disc loaded from a writable file is saved
back when the drive motor stops; Insert Disc also takes a source); **Keys** has
keys a host keyboard lacks; **View** sets the size.

The first run starts with blank CMOS RAM, so Arcslop holds DELETE at power-on
and RISC OS writes its default configuration.

## Programs

Write BBC BASIC V (`.bas`) or ARM assembler (`.asm`) on the host, and run it
with `--run` or **Disc > Run Program**. The devkit builds it onto an ADFS disc
in drive 0; once the desktop is up, Arcslop presses F12 and types
`Run ADFS::0.$.NAME`. BASIC runs in BASIC V; assembled code that starts at
&8000 is an Absolute file, run as an application, and should end with
`SWI "OS_Exit"`. Mistakes are reported with the file and line, as in
`programs/hello.asm:7: No such label or constant: lop`.

To make disc images to keep, or to use on another emulator or a real machine:

```sh
./gradlew :devkit:buildPrograms   # every source in programs/ -> programs/build/programs.adl
./gradlew :devkit:run --args="programs/hello.asm -o hello.adl"
./gradlew :devkit:run --args="--list hello.adl"
```

[`programs/README.md`](programs/README.md) describes the BASIC and assembler
syntax and the devkit's own options.

## What is emulated

| Part | File | Notes |
|---|---|---|
| ARM2 | `cpu/.../Arm2.kt` | 26-bit, all four modes and banked registers, MUL/MLA, aborts; S/N/I cycle timing at 8 MHz. No SWP or coprocessors, as on the ARM2 |
| Disassembler | `cpu/.../Disassembler.kt` | Acorn syntax |
| MEMC1a | `archimedes/.../Memc.kt` | Page table (CAM) and protection levels, 512K-4M RAM, ROM at 0 after reset, video, cursor and sound DMA |
| IOC | `archimedes/.../Ioc.kt` | Timers, IRQ/FIQ, the keyboard serial link, I2C, the peripheral banks; no podules |
| VIDC1a | `archimedes/.../Vidc.kt` | Line-based picture, 1-8 bpp, cursor, logarithmic stereo sound |
| Keyboard | `archimedes/.../Keyboard.kt` | The keyboard's own processor, at the protocol level: keys, mouse, LEDs |
| PCF8583 | `archimedes/.../Pcf8583.kt` | CMOS RAM and the real-time clock, on I2C |
| WD1772 | `archimedes/.../Wd1772.kt` | Floppy controller with ADFS D/E (800K), L (640K), M and S images |

The machine runs about eight times faster than real time (25 seconds in about 3) when
nothing holds it back.

## Build and test

```sh
./gradlew :cpu:jvmTest :archimedes:jvmTest :devkit:jvmTest :desktop:jvmTest
./gradlew :desktop:fatJar     # build arcslop.jar
```

The ROM tests boot RISC OS headless: to the desktop, with DELETE held to reset
the CMOS RAM, and with a blank disc that is formatted (`*Format 0 L`) and
saved to. They write pictures to `archimedes/build/test-frames/`.

## Devkit module

`devkit/src/commonMain/kotlin/arcslop/devkit` builds programs for the
Archimedes on the host. It knows nothing of the emulator. It follows
Beebslop's devkit, rewritten for BASIC V, the ARM and ADFS.

- `BasicTokeniser.kt`, `BasicKeywords.kt`: BASIC V source to the tokenised
  program BASIC keeps at PAGE (&8F00). The keyword table, with its two-byte
  tokens (&C6, &C7 and &C8 prefixes), is the ROM's own. The rules are
  BASIC's: `PRINTX` is `PRINT X`, `COUNTER` stays a name, nothing is
  tokenised after `PROC` or `FN` or in strings, line numbers after `GOTO` and
  friends are encoded, and an `ELSE` that starts a line becomes &CC.
- `Assembler.kt`, `Expression.kt`: a multi-pass ARM2 assembler in the syntax of
  BASIC V's `[ ... ]`, with BASIC expressions (including `%` binary and the
  shifts `<<`, `>>` and `>>>`) and `SWI "OS_..."` names from the kernel's own
  list.
- `Adfs.kt`: writes and reads ADFS L-format (640K) discs with the old map and
  old directories, matching byte for byte what RISC OS writes, check bytes
  included.
- `Devkit.kt` (JVM): the `devkit` command line behind `:devkit:run` and
  `:devkit:buildPrograms`.

`archimedes/.../Typist.kt` types for `--run`, `--type` and Paste as Typing.
Its character map was found by typing every key into BASIC: RISC OS 3.11's UK
keyboard has `@` on Shift+2 and `"` on Shift+'.

The tests check the keyword table against the ROM, and the assembler against
the disassembler. Against the real ROM, they type a program that uses every
tokeniser rule into BASIC and compare what BASIC stores with the tokeniser's
output byte for byte. They also run BASIC and machine code from the devkit's
discs, and read back the files those programs write.

## Licence

BSD 3-Clause; see [LICENSE](LICENSE) and [NOTICE](NOTICE). The RISC OS ROM is
Acorn's and is not covered by it. See [ACKNOWLEDGEMENTS](ACKNOWLEDGEMENTS.md)
for the work Arcslop relies on.
