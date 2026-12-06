# Acknowledgements

Arcslop exists because many people worked out how the Archimedes behaves, and
wrote it down. This is a record of the work it relies on.

## The machine

The Acorn Archimedes was launched in 1987. Sophie Wilson designed the ARM
instruction set and Steve Furber its implementation; the ARM2, MEMC, IOC and
VIDC chips were designed at Acorn by a small team. RISC OS 3.11 (1992) is the
operating system Arcslop runs.

## Sources

- **Acorn's data sheets** for the ARM2, MEMC1a, IOC and VIDC1a, and the
  *Archimedes Technical Reference Manual* and *RISC OS Programmer's Reference
  Manuals*: the registers, timings, the keyboard protocol and ADFS formats.
- **[MAME](https://github.com/mamedev/mame)**: its Archimedes driver and its
  MEMC, IOC and VIDC devices were read as a reference for behaviour, such as
  the RAM row mirroring on 512K and 1M machines. No code was copied. Its ROM
  hashes confirmed our RISC OS 3.11 image.
- **Elkslop and Beebslop**: the project layout, the desktop front end's shape
  and the test style.
- The Philips **PCF8583** and Western Digital **WD1772** data sheets.
