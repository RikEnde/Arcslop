# Arcslop

An emulator of the ARM2 Acorn Archimedes machines (the A305, A310, A3000 and
the A400 series, the first ARM machines) in Kotlin Multiplatform. It is built the same way as its siblings
[Elkslop](https://github.com/RikEnde/elkslop) (Acorn Electron) and Beebslop
(BBC Micro): a platform-free emulation core, a Swing desktop front end, and
headless tests that run the real ROM.

It runs RISC OS 3.11 to the desktop, reads and writes ADFS floppy discs and
the A400 series' ST506 hard disc, and plays sound. By default it is an
A440/1: 4MB of RAM and a 20MB hard disc.

## Run it

```sh
./run.sh                               # open the emulator window
./run.sh --scale 2                     # a 1664 x 1152 window
./run.sh --disc mydisc.adf             # with a disc in drive 0
./run.sh --model A310                  # a 1MB A310, with no hard disc
./run.sh --run programs/circles.bas    # build a BASIC source onto a disc and run it
./run.sh --run programs/hello.asm      # the same for ARM assembler
./run.sh --screenshot desktop.png      # no window: boot, save a PNG, exit
./run.sh --disassemble 3800000-3800040 # no window: boot, then list ARM code
./run.sh --run programs/hello.asm --break loop   # stop at a label, in the debugger
./run.sh --help
```

`run.sh` builds `desktop/build/libs/arcslop.jar` with Gradle if needed, then
runs it. It needs a JDK 17 or newer: `$JAVA_HOME`, else `.tools/jdk`, else
`java` on the `PATH`. The ROM is built into the jar.

| Option | Meaning |
|---|---|
| `--roms DIR` | Directory with `riscos311.rom` (default: built in) |
| `--model NAME` | `A305`, `A310`, `A3000`, `A410/1`, `A420/1`, `A440` or `A440/1` (default: `A440/1`) |
| `--ram SIZE` | `512K`, `1M`, `2M` or `4M`, in place of the model's own |
| `--hd FILE` | The hard disc image for drive :4 (default: `~/.arcslop/harddisc4.hdf`, made blank if missing). Without a window, a blank disc unless this is given |
| `--cmos FILE` | Where the CMOS RAM is kept (default: `~/.arcslop/cmos.bin`); a missing file starts with RISC OS's defaults |
| `--scale N` | Window size: 1, 1.5 or 2; 1 is 832 x 576 |
| `--disc FILE` | Put an ADFS disc image (`.adf`, `.adl`) in drive 0; a BASIC (`.bas`) or assembler (`.asm`) source is built onto a disc first |
| `--disc1 FILE` | Put an ADFS disc image or source in drive 1 |
| `--run FILE` | Build a source onto a disc in drive 0, then at the desktop open the command line and run it |
| `--type TEXT` | At the desktop, open the command line (F12) and type TEXT; `\n` starts a new line |
| `--screenshot FILE` | Run without a window, save a PNG of the picture, then exit |
| `--seconds N` | Seconds to run before the screenshot or listing (default: 25; longer if `--run` or `--type` is still typing, and with `--break` at least 10 more after it) |
| `--disassemble A-B` | Run without a window, then list the code from hex address A to B |
| `--break ADDR` | Stop at ADDR and open the debugger; repeat for more. ADDR is hex, or a label in the `--run` program. With `--run` or `--type` it is set once the command line opens. Without a window (with `--disassemble` or `--screenshot`), the run ends there and the registers are printed |
| `--no-sound` | Run without sound |

Over the picture, the Archimedes pointer is where your pointer is: the left
button is SELECT, the right MENU and the middle ADJUST. For games that read the
mouse's movement instead, Machine > Capture Mouse, Cmd+M (Ctrl+Shift+M off
macOS), hands the mouse over until you press it again. Keys are mapped by position on a UK layout; End is COPY, Pause
is BREAK and Option/Alt is ALT. F12 at the desktop opens a command line.

**Machine** has Pause, Reset, Power Cycle, Restart As (switch to another model, keeping the CMOS RAM, floppies and hard disc), Capture Mouse and Sound; **Edit**
has Paste as Typing; **Disc** has Run Program (Cmd+R), which builds a source
and runs it as `--run` does, and inserts, makes, ejects, write-protects and
saves the discs in drives 0 and 1 (a disc loaded from a writable file is saved
back when the drive motor stops; Insert Disc also takes a source); **Debug**
opens the debugger; **Keys** has keys a host keyboard lacks; **View** sets the
size.

The first run starts with blank CMOS RAM, so Arcslop holds DELETE at power-on
and RISC OS writes its default configuration.

### Models

| Model | RAM | Hard disc |
|---|---|---|
| A305 | 512K | |
| A310, A3000 | 1MB | |
| A410/1 | 1MB | Controller only (`--hd` adds a drive) |
| A420/1 | 2MB | 20MB |
| A440, A440/1 | 4MB | 20MB |

The chips are the same in all of them; the A3000 is an A310 in a keyboard
case. Every model has the MEMC1a, which RISC OS 3 needs; the first A305s, A310s
and A440s had the MEMC1. The A440's hard disc interface is modelled as the
A440/1's.

The hard disc is drive :4 (`HardDisc4` on the icon bar). Its image is the
disc's 256-byte sectors in order, 32 to a track and 4 heads, so a 20MB disc
(615 cylinders) is 20,152,320 bytes; it is saved back a couple of seconds
after RISC OS last writes to it, and when Arcslop quits. A missing image is
made blank, formatted as RISC OS 2 formatted hard discs (old map, new
directories), which RISC OS 3.11 uses as it is. On a model with a hard disc,
RISC OS is configured for one (`*Configure HardDiscs 1`) if the CMOS RAM
doesn't say so already.

### Debugger

**Debug > Debugger...** (Cmd+B on macOS, Ctrl+Shift+B elsewhere) opens a
window on the running machine. It shows:

- the code around the PC, with SWI names (`SWI OS_WriteC`) and labels;
- R0-R14, the PC and the flags of the current mode;
- R13 and R14 of every mode, and FIQ's own R8-R12;
- the stack upwards from R13, the breakpoints, and a memory dump.

While the machine runs they update ten times a second, from a copy of memory
made on the emulation thread. When it stops, the code follows the PC.

| Key | Action |
|---|---|
| F5 | Continue |
| F6 | Pause |
| F7 | Step into: one instruction, or into an exception handler |
| F8 | Step over: a `BL`, a `SWI`, or a call made by `MOV R14,PC` and a jump, runs whole; interrupts on the way run to their return |
| Shift+F8 | Step out: run until the routine or handler returns |
| F9 | Toggle the breakpoint on the selected line |

These keys work in the debugger window; in the main window they are still the
Archimedes' function keys. On macOS, hold Fn for them if they control the Mac.

Click a line's left edge, or double-click it, to toggle its breakpoint. Right-click
for Run to Here, and to show the code or memory a branch or load points at. **Go
to** and the memory address take hex, a label, or a register (`R13`, `PC`).
Closing the window stops the updates; breakpoints stay set. **Debug > Break into
Debugger** pauses the machine and opens the window.

The ARM has no call or return instructions, so stepping goes by the idioms:
a return writes the PC from R14 (`MOV PC,R14`, `MOVS PC,R14`,
`SUBS PC,R14,#4`), loads it with `LDM`, or pops it with `LDR PC,[R13],#4`.
Code that returns some other way, such as through a jump table, can make step
out run on to the next breakpoint.

Wimp tasks all run at &8000, swapped in turn, so a breakpoint in application
space can stop in whichever task is there. `--break` with `--run` waits until
the command line is open, when only the program will run there.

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

## Discs

`discs/hello.adl` is a disc made by the devkit, with `programs/helloworld.bas`
on it as `Hello`. Run `./run.sh --disc discs/hello.adl` and then, at the F12
command line, `Run ADFS::0.Hello`, or double-click it in the filer. Rebuild it
with `./gradlew :devkit:run --args="programs/helloworld.bas --name Hello --title Hello -o discs/hello.adl"`.

### The Apps discs

RISC OS 3.11 machines came with two Applications discs: Draw's and Paint's
examples, !Alarm, !Calc, !Chars, !Help, !Maestro, games such as !Patience,
the printer drivers, fonts and more. RISCOS Ltd (now 3QD Developments) offers
them as zips in <https://www.riscos.com/ftp_space/310/index.htm>, for
personal use on an emulator only: they may not be passed on, so `discs/` is
ignored by git and the images have to be built on each machine.

```sh
mkdir -p build/riscos-apps && cd build/riscos-apps
curl -O https://www.riscos.com/ftp_space/310/files/app1.zip \
     -O https://www.riscos.com/ftp_space/310/files/app2.zip
cd ../..
./gradlew :devkit:run --args="--zip build/riscos-apps/app1.zip --format E --title Apps1 -o discs/apps1.adf"
./gradlew :devkit:run --args="--zip build/riscos-apps/app2.zip --format E --title Apps2 -o discs/apps2.adf"
./gradlew :desktop:run --args="--disc discs/apps1.adf"
```

Apps 1 needs the 800K E format. Open the drive from the icon bar and
double-click an application. At the F12 command line, start one with
`*WimpTask Run ADFS::0.!Patience` (a plain `Run` says the Wimp is active).

## What is emulated

| Part | File | Notes |
|---|---|---|
| ARM2 | `cpu/.../Arm2.kt` | 26-bit, all four modes and banked registers, MUL/MLA, aborts; S/N/I cycle timing at 8 MHz. No SWP or coprocessors, as on the ARM2 |
| Disassembler | `cpu/.../Disassembler.kt` | Acorn syntax |
| Debugger | `cpu/.../Debugger.kt`, `debugger/` | Breakpoints and stepping for any ARM2 machine; the Swing window |
| MEMC1a | `archimedes/.../Memc.kt` | Page table (CAM) and protection levels, 512K-4M RAM, ROM at 0 after reset, video, cursor and sound DMA |
| IOC | `archimedes/.../Ioc.kt` | Timers, IRQ/FIQ, the keyboard serial link, I2C, the peripheral banks; no podules |
| VIDC1a | `archimedes/.../Vidc.kt` | Line-based picture, 1-8 bpp, cursor, logarithmic stereo sound |
| Keyboard | `archimedes/.../Keyboard.kt` | The keyboard's own processor, at the protocol level: keys, mouse, LEDs |
| PCF8583 | `archimedes/.../Pcf8583.kt` | CMOS RAM and the real-time clock, on I2C |
| WD1772 | `archimedes/.../Wd1772.kt` | Floppy controller with ADFS D/E (800K), L (640K), M and S images |
| HD63463 | `archimedes/.../Hd63463.kt` | The A4x0/1's ST506 hard disc controller, at `&32D0000`, as RISC OS's ADFS drives it; commands finish at once |

The machine runs about eight times faster than real time (25 seconds in about 3) when
nothing holds it back.

## Build and test

```sh
./gradlew :cpu:jvmTest :archimedes:jvmTest :debugger:jvmTest :devkit:jvmTest :desktop:jvmTest
./gradlew :desktop:fatJar     # build arcslop.jar
./gradlew :desktop:packageDmg # macOS installer: desktop/build/jpackage/dmg/Arcslop-1.0.0.dmg
./gradlew :desktop:packageApp # just the app (Arcslop.app on macOS), on any OS
```

The packages, built by jpackage from the JDK that runs Gradle, carry their own
Java runtime and `discs/hello.adl`; the Apps discs stay out, as they may not
be passed on. They aren't signed, so macOS asks before opening the app the
first time (Control-click it and choose Open).

The ROM tests boot RISC OS headless: to the desktop, with DELETE held to reset
the CMOS RAM, and with a blank disc that is formatted (`*Format 0 L`) and
saved to; and as an A440/1 that reads, writes and makes directories on a
devkit hard disc, and loads and saves a file over several cylinders. They
write pictures to `archimedes/build/test-frames/` and `devkit/build/test-frames/`.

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
- `AdfsE.kt`: E-format (800K) discs, with the new map (fragments, zone check)
  and the new "Nick" directories. A blank disc matches what `*Format 0 E`
  writes; RISC OS's `*CheckMap` passes the devkit's discs.
- `AdfsHardDisc.kt`: ST506 hard discs as RISC OS 2 formatted them: the old
  map, new directories, and the boot block at `&C00` with the disc record
  FileCore mounts the disc by.
- `RiscOsZip.kt` (JVM): zips made on RISC OS, such as by SparkFS, read with
  each file's type, date and attributes from the Acorn extra field. It reads
  the zip itself, as SparkFS's field claims more bytes than it holds and Java
  refuses it.
- `Devkit.kt` (JVM): the `devkit` command line behind `:devkit:run` and
  `:devkit:buildPrograms`.

`archimedes/.../Typist.kt` types for `--run`, `--type` and Paste as Typing.
Its character map was found by typing every key into BASIC: RISC OS 3.11's UK
keyboard has `@` on Shift+2 and `"` on Shift+'.

The tests check the keyword table against the ROM, and the assembler against
the disassembler. Against the real ROM, they type a program that uses every
tokeniser rule into BASIC and compare what BASIC stores with the tokeniser's
output byte for byte. They also run BASIC and machine code from the devkit's
discs (L and E format), and read back the files those programs write.

## Licence

BSD 3-Clause; see [LICENSE](LICENSE) and [NOTICE](NOTICE). The RISC OS ROM is
Acorn's and is not covered by it. See [ACKNOWLEDGEMENTS](ACKNOWLEDGEMENTS.md)
for the work Arcslop relies on.
