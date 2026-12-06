REM Circles: BBC BASIC V's graphics in MODE 12 (640 x 256, 16 colours).
REM Build with the devkit, or run with: ./run.sh --run programs/circles.bas
MODE 12
OFF
FOR I% = 1 TO 15
  GCOL I%
  CIRCLE FILL 640, 512, 480 - I% * 30
NEXT
COLOUR 7
PRINT TAB(28, 1) "Hello from BASIC V"
PRINT TAB(26, 30) "Press a key to finish";
A% = GET
ON
