REM Noise: fills screen memory with random numbers, a word at a time,
REM over and over until a key is pressed.
REM Run with: ./run.sh --run programs/noise.bas
MODE 9
OFF
REM Ask RISC OS where the screen is (VDU variable 148, ScreenStart) and how
REM big it is (mode variable 7, ScreenSize): they depend on the machine.
DIM B% 15
B%!0 = 148 : B%!4 = 7 : B%!8 = -1
SYS "OS_ReadVduVariables", B%, B%
S% = B%!0 : L% = B%!4
REPEAT
  FOR A% = S% TO S% + L% - 4 STEP 4
    !A% = RND
  NEXT
UNTIL INKEY(0) <> -1
ON
