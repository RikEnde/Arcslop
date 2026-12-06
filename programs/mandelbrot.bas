REM Mandelbrot: the Mandelbrot set in MODE 9 (320 x 256, 16 colours).
REM It uses integers, not floating point: numbers are in fixed point, with
REM 12 bits of fraction (4096 is 1.0), which BASIC V works out far faster.
REM The set is the same above and below the real axis, so each point is
REM worked out once and drawn twice.
REM Run with: ./run.sh --run programs/mandelbrot.bas
MODE 9
OFF
REM Colour 0 (black) is the set; 1-15 run from deep blue to yellow.
FOR C% = 1 TO 15
  COLOUR C%, C% * 17, C% * C%, 255 - C% * 17
NEXT
DEPTH% = 32
W% = 41 : REM 0.01: each pixel is 0.01 wide
T% = TIME
FOR Y% = 0 TO 127
  CI% = (128 - Y%) * W%
  FOR X% = 0 TO 319
    CR% = (X% - 160) * W% - 2458 : REM centred on -0.6
    ZR% = 0 : ZI% = 0 : N% = 0
    REPEAT
      R2% = ZR% * ZR% >> 12
      I2% = ZI% * ZI% >> 12
      ZI% = (ZR% * ZI% >> 11) + CI%
      ZR% = R2% - I2% + CR%
      N% += 1
    UNTIL N% = DEPTH% OR R2% + I2% > 16384
    IF N% = DEPTH% THEN GCOL 0 ELSE GCOL N% MOD 15 + 1
    PLOT 69, X% * 4, 1020 - Y% * 4
    PLOT 69, X% * 4, Y% * 4
  NEXT
NEXT
COLOUR 15
PRINT TAB(0, 0) "Drawn in "; (TIME - T%) DIV 100; " seconds";
A% = GET
ON
