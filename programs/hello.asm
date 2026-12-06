; Hello: an Absolute file, loaded and run at &8000 like any RISC OS application.
; Run with: ./run.sh --run programs/hello.asm
.start    ADR    R0, greeting
          SWI    "OS_Write0"         ; print the string at R0
          SWI    "OS_NewLine"
          MOV    R1, #ASC"1"         ; then count from 1 to 9
.loop     MOV    R0, R1
          SWI    "OS_WriteC"
          SWI    "OS_WriteI"+ASC" "  ; OS_WriteI+c prints c
          ADD    R1, R1, #1
          CMP    R1, #ASC"9"
          BLE    loop
          SWI    "OS_NewLine"
          SWI    "OS_Exit"
.greeting EQUS   "Hello from ARM code" : EQUB 0
          ALIGN
