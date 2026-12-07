; Mandelbrot: the Mandelbrot set in MODE 9, in ARM code. The same sums, view
; and colours as mandelbrot.bas, so the two can be compared: fixed point with
; 12 bits of fraction (4096 is 1.0), each point worked out once and drawn
; above and below the real axis.
; Run with: ./run.sh --run programs/mandelbrot.asm
;
; Registers in the main loop:
;   R3 Y (0-127)       R4 X (0-319)       R5 CI    R6 CR
;   R7 ZR    R8 ZI     R9 N (iterations)  R10 ZR*ZR   R11 ZI*ZI   R12 scratch
; R0-R2 carry SWI arguments; SWIs keep the other registers.

depth   = 32          ; iterations before a point counts as in the set
width   = 41          ; 0.01 in fixed point: each pixel is 0.01 wide
left    = 2458        ; 0.6 in fixed point: the picture is centred on -0.6
escape  = 16384       ; 4.0: |Z|^2 beyond this escapes

.start    SWI    "OS_WriteI"+22         ; MODE 9
          SWI    "OS_WriteI"+9
          ADR    R0, cursorOff          ; VDU 23,1,0;0;0;0; hides the cursor
          MOV    R1, #10
          SWI    "OS_WriteN"

; Colours 1-15 run from deep blue to yellow: VDU 19,C,16,R,G,B.
          MOV    R3, #1
.palette  SWI    "OS_WriteI"+19
          MOV    R0, R3
          SWI    "OS_WriteC"
          SWI    "OS_WriteI"+16
          ADD    R0, R3, R3, LSL #4     ; red C*17
          SWI    "OS_WriteC"
          MUL    R0, R3, R3             ; green C*C
          SWI    "OS_WriteC"
          ADD    R0, R3, R3, LSL #4     ; blue 255-C*17
          RSB    R0, R0, #255
          SWI    "OS_WriteC"
          ADD    R3, R3, #1
          CMP    R3, #16
          BNE    palette

          SWI    "OS_ReadMonotonicTime"
          STR    R0, startTime

          MOV    R3, #0                 ; Y
.row      RSB    R0, R3, #128           ; CI = (128-Y)*width
          MOV    R1, #width
          MUL    R5, R0, R1
          MOV    R4, #0                 ; X
.column   SUB    R0, R4, #160           ; CR = (X-160)*width - left
          MOV    R1, #width
          MUL    R6, R0, R1
          LDR    R12, leftValue
          SUB    R6, R6, R12
          MOV    R7, #0                 ; Z = 0
          MOV    R8, #0
          MOV    R9, #0

.iterate  MUL    R10, R7, R7            ; ZR*ZR
          MOV    R10, R10, ASR #12
          MUL    R11, R8, R8            ; ZI*ZI
          MOV    R11, R11, ASR #12
          MUL    R12, R7, R8            ; ZI = 2*ZR*ZI + CI
          ADD    R8, R5, R12, ASR #11
          SUB    R7, R10, R11           ; ZR = ZR*ZR - ZI*ZI + CR
          ADD    R7, R7, R6
          ADD    R9, R9, #1
          CMP    R9, #depth
          BEQ    inside
          ADD    R12, R10, R11
          CMP    R12, #escape
          BLE    iterate

          MOV    R0, R9                 ; outside: colour N MOD 15 + 1
.modulo   CMP    R0, #15
          SUBGE  R0, R0, #15
          BGE    modulo
          ADD    R0, R0, #1
          B      plot
.inside   MOV    R0, #0                 ; in the set: black

.plot     SWI    "OS_WriteI"+18         ; GCOL 0,R0
          SWI    "OS_WriteI"+0
          SWI    "OS_WriteC"
          MOV    R0, #69                ; PLOT 69 (a point) above the axis...
          MOV    R1, R4, LSL #2
          MOV    R2, R3, LSL #2
          RSB    R2, R2, #1020
          SWI    "OS_Plot"
          MOV    R2, R3, LSL #2         ; ...and below it
          SWI    "OS_Plot"

          ADD    R4, R4, #1
          CMP    R4, #320
          BNE    column
          ADD    R3, R3, #1
          CMP    R3, #128
          BNE    row

; "Drawn in N seconds", in white at the top left.
          SWI    "OS_ReadMonotonicTime"
          LDR    R1, startTime
          SUB    R3, R0, R1             ; centiseconds
          MOV    R2, #0
.hundred  CMP    R3, #100               ; R2 = R3 DIV 100
          SUBHS  R3, R3, #100
          ADDHS  R2, R2, #1
          BHS    hundred
          SWI    "OS_WriteI"+17         ; COLOUR 15
          SWI    "OS_WriteI"+15
          SWI    "OS_WriteI"+31         ; TAB(0,0)
          SWI    "OS_WriteI"+0
          SWI    "OS_WriteI"+0
          ADR    R0, drawnIn
          SWI    "OS_Write0"

; Print R2 in decimal: count each power of ten, skipping leading zeros.
          MOV    R3, R2
          ADR    R4, powers
          MOV    R5, #0                 ; set once a digit is printed
.digit    LDR    R6, [R4], #4
          MOV    R1, #0
.count    CMP    R3, R6
          SUBHS  R3, R3, R6
          ADDHS  R1, R1, #1
          BHS    count
          CMP    R1, #0
          MOVNE  R5, #1
          CMP    R6, #1
          MOVEQ  R5, #1                 ; always print the units
          CMP    R5, #0
          ADDNE  R0, R1, #ASC"0"
          SWINE  "OS_WriteC"
          CMP    R6, #1
          BNE    digit

          ADR    R0, seconds
          SWI    "OS_Write0"
          SWI    "OS_ReadC"             ; wait for a key
          ADR    R0, cursorOn
          MOV    R1, #10
          SWI    "OS_WriteN"
          SWI    "OS_Exit"

.startTime  EQUD 0
.leftValue  EQUD left
.powers     EQUD 10000, 1000, 100, 10, 1
.cursorOff  EQUB 23, 1, 0, 0, 0, 0, 0, 0, 0, 0
.cursorOn   EQUB 23, 1, 1, 0, 0, 0, 0, 0, 0, 0
.drawnIn    EQUS "Drawn in " : EQUB 0
.seconds    EQUS " seconds" : EQUB 0
