# Programs

Sources for the Archimedes, built by the devkit onto an ADFS disc.

- `circles.bas`: BBC BASIC V graphics in MODE 12. `./run.sh --run programs/circles.bas`
- `mandelbrot.bas`: the Mandelbrot set in MODE 9, in fixed-point integer
  arithmetic; 217 seconds on an A310 (238 with floating point instead).
  `./run.sh --run programs/mandelbrot.bas`
- `mandelbrot.asm`: the same sums, view and colours in ARM code; 19 seconds.
  `./run.sh --run programs/mandelbrot.asm`
- `helloworld.bas`: prints "Hello, world!". `./run.sh --run programs/helloworld.bas`
- `hello.asm`: an Absolute file in ARM code that prints and counts. `./run.sh --run programs/hello.asm`
- `noise.bas`: writes random words straight into screen memory, found with
  `OS_ReadVduVariables`, until a key is pressed. `./run.sh --run programs/noise.bas`

`./gradlew :devkit:buildPrograms` puts every `.bas` and `.asm` here on one
disc, `programs/build/programs.adl`.

## BASIC

The text of a BBC BASIC V program, as you would type it. Line numbers are
optional: lines without one are numbered in tens. Keywords are upper case, as
on the machine. The devkit stores the program exactly as BASIC would if you
typed it in, so `LIST` shows it unchanged.

As on the machine, a variable can't start with a keyword: `STEP%` is read as
`STEP` and `%`, a syntax error, and `PIX%` as `PI` and `X%`.

## Assembler

The syntax of BASIC V's inline assembler, between `[` and `]`, without the
brackets:

```
; A comment, to the end of the line (\ works too)
count = 10              ; a constant
          P% = &8000    ; where code goes (the default)
.start    MOV   R0, #count
          ADR   R1, text           ; an address, made from PC
          LDMFD R13!, {R0-R3, PC}^
          SWI   "OS_WriteC"        ; or SWI &0; "XOS_..." sets the X bit
          SWI   "OS_WriteI"+ASC"A"
.text     EQUS  "Hi" : EQUB 0      ; also EQUW, EQUD, and DCB, DCW, DCD, DCS
          ALIGN                    ; to the next word, before more code
```

- Every ARM2 instruction, with conditions and the `S`, `P`, `B` and `T`
  suffixes, stack (`FD`, `ED`, `FA`, `EA`) and plain (`IA`, `IB`, `DA`, `DB`)
  block transfer modes, `!` and `^`. Registers are `R0`-`R15`, `PC`, `LR` and `SP`.
- Operands are BASIC expressions: `&` hex, `%` binary, `ASC"A"`, `DIV`, `MOD`,
  `AND`, `OR`, `EOR`, `<<`, `>>`, `>>>` and labels, before or after.
- The SWI names are the kernel's (`OS_...`). For others, such as Wimp SWIs, use
  the number.

Code that starts at &8000 becomes an Absolute file, which `*Run` loads at
&8000 and runs as an application; it should end with `SWI "OS_Exit"`. Code
elsewhere keeps its load and execution addresses (`--exec` names where it
starts).

## The devkit command

```
./gradlew :devkit:run --args="--help"
```

```
Usage: devkit [options] FILE...
  -o FILE         The disc image to write (default: the first file's name, with
                  .adl or .adf for the format)
  --format F      L: 640K, old map, .adl (the default); E: 800K, new map, .adf
  --zip FILE      Put the contents of a zip made on RISC OS (such as by SparkFS)
                  on the disc, keeping file types, dates and directories
  --name NAME     The name on disc, up to 10 characters (one file only)
  --exec ADDR     Where machine code starts: a label or hex address
  --title NAME    The disc's name (default: Arcslop)
  --boot N        The boot option, as *Opt 4,N (default: 0)
  --symbols       Print the labels and constants of each assembled source
  --all DIR       Put every source in DIR on one disc
  --list FILE     List the files on a disc image
```

Files that aren't sources go on the disc as they are: `NAME,xxx` gets file
type `xxx`, as RISC OS names files on other systems; `.txt` is Text and
anything else Data. The discs are L format (640K) by default, which RISC OS
3.11 reads and writes, in `.adl` images with the sides interleaved track by
track. `--format E` makes 800K discs with the new map, in `.adf` images, for
more than fits on an L disc.
