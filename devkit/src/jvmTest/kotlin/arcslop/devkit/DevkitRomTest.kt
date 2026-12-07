// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.devkit

import arcslop.archimedes.ArcMachine
import arcslop.archimedes.FloppyDisc
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/** The devkit against RISC OS 3.11 itself: its BASIC, its filing system and its CPU. */
class DevkitRomTest {
    @Test
    fun tokenisedProgramsAreWhatBasicStores() {
        val machine = desktop()
        machine.command("basic")
        for (line in PROGRAM.lines()) machine.type(line + "\n")
        machine.savePicture("tokeniser")
        val expected = BasicTokeniser.tokenise(PROGRAM)
        val actual = machine.peekBytes(PAGE, expected.size)
        val first = expected.indices.firstOrNull { expected[it] != actual[it] }
        if (first != null) {
            // Name the line: walk the program from PAGE.
            var at = 0
            while (at + expected[at + 3].toInt().and(0xFF) <= first) at += expected[at + 3].toInt() and 0xFF
            val number = (expected[at + 1].toInt() and 0xFF) * 256 + (expected[at + 2].toInt() and 0xFF)
            val length = expected[at + 3].toInt() and 0xFF
            fun hex(bytes: ByteArray) = bytes.joinToString(" ") { "%02X".format(it) }
            throw AssertionError(
                "Line $number differs at byte ${first - at}:\n" +
                    "  devkit: ${hex(expected.copyOfRange(at, at + length))}\n" +
                    "  BASIC:  ${hex(actual.copyOfRange(at, minOf(actual.size, at + maxOf(length, actual[at + 3].toInt() and 0xFF))))}",
            )
        }
    }

    @Test
    fun basicRunsFromADevkitDisc() {
        val program = Program(Adfs.typedFile("Hello", Adfs.TYPE_BASIC, BasicTokeniser.tokenise(
            """
            X%=OPENOUT("ADFS::0.$.Out")
            BPUT#X%,"OK"
            CLOSE#X%
            """.trimIndent(),
        )))
        val disc = runFromDisc(program, "basic")
        val out = assertIs<AdfsFile>(assertNotNull(disc.root["Out"], "BASIC wrote no Out"))
        assertEquals("OK\n", out.data.decodeToString())
    }

    @Test
    fun riscOsUsesADevkitEDisc() {
        // RISC OS runs the program from the root, which reads a file two directories down
        // (in a shared fragment) and saves its own; the devkit reads the disc back.
        val program = Program(Adfs.typedFile("Hello", Adfs.TYPE_BASIC, BasicTokeniser.tokenise(
            """
            X%=OPENIN("ADFS::0.$.!App.Deeper.Inner")
            A$=GET$#X%
            CLOSE#X%
            OSCLI("CDir ADFS::0.$.New")
            X%=OPENOUT("ADFS::0.$.New.Out")
            BPUT#X%,A$+"!"
            CLOSE#X%
            """.trimIndent(),
        )))
        val app = AdfsDirectory(
            "!App",
            listOf(
                Adfs.typedFile("!Run", 0xFEB, "Echo".encodeToByteArray()),
                AdfsFile("Big", 0, 0, ByteArray(5000) { it.toByte() }),
                AdfsDirectory("Deeper", listOf(Adfs.typedFile("Inner", Adfs.TYPE_TEXT, "Inside".encodeToByteArray()))),
            ),
        )
        val machine: ArcMachine = desktop()
        val disc = FloppyDisc.fromImage(Devkit.disc(listOf(program), format = AdfsFormat.E, entries = listOf(app)))
        machine.fdc.drives[0] = disc
        machine.command(program.runCommand)
        machine.runForSeconds(10.0)
        machine.command("CheckMap :0")
        machine.runForSeconds(3.0)
        machine.savePicture("e-format")
        val read = Adfs.read(disc.toImage())
        val out = assertIs<AdfsFile>(assertNotNull(assertIs<AdfsDirectory>(read.root["New"])["Out"], "BASIC wrote no New.Out"))
        assertEquals("Inside!\n", out.data.decodeToString())
        val big = assertIs<AdfsFile>(assertIs<AdfsDirectory>(read.root["!App"])["Big"])
        assertContentEquals(ByteArray(5000) { it.toByte() }, big.data)
    }

    @Test
    fun machineCodeRunsFromADevkitDisc() {
        val assembly = Assembler.assemble(
            """
                    ADR R0, command
                    SWI "OS_CLI"
                    SWI "OS_Exit"
            .command EQUS "Save ADFS::0.$.Out 8000 +40" : EQUB 0
            """.trimIndent(),
        )
        val program = Program(Adfs.typedFile("Code", Adfs.TYPE_ABSOLUTE, assembly.code))
        val disc = runFromDisc(program, "code")
        val out = assertIs<AdfsFile>(assertNotNull(disc.root["Out"], "the code saved no Out"))
        assertContentEquals(assembly.code.copyOf(0x40), out.data)
    }

    /** Puts [program] on a devkit disc in drive 0, runs it at the command line, and reads the disc back. */
    private fun runFromDisc(program: Program, picture: String): AdfsDisc {
        val machine: ArcMachine = desktop()
        val disc = FloppyDisc.fromImage(Devkit.disc(listOf(program)))
        machine.fdc.drives[0] = disc
        machine.command(program.runCommand)
        machine.runForSeconds(10.0)
        machine.savePicture(picture)
        return Adfs.read(disc.toImage())
    }

    private companion object {
        /** Where RISC OS 3.11's BASIC puts the program. */
        const val PAGE = 0x8F00

        /** Every kind of line the tokeniser has a rule for, typed at BASIC's prompt and built by the devkit. */
        val PROGRAM = """
            10 REM Tokeniser check: PRINT and GOTO stay as they are
            20 PRINTX:PRINT "PRINT";COUNTER,ANDY
            30 IF X>1 THEN 20 ELSE 40
            40 IF X THEN
            50 PRINT "yes"
            60 ELSE
            70 PRINT "no":ELSE PRINT
            80 ENDIF
            90 CASE X OF
            100 WHEN 1,2:PRINT "small"
            110 OTHERWISE PRINT "big"
            120 ENDCASE
            130 WHILE X<3:X+=1:ENDWHILE
            140 REPEAT X-=1 UNTIL X<=0
            150 PROCPRINTIT(FNTOP(1)):TIME=0:T=TIME:PTR#F=0
            160 DEF PROCPRINTIT(A):LOCAL B:B=A*2 DIV 3 MOD 2:ENDPROC
            170 DEF FNTOP(A)=A EOR &FF OR %101 AND NOT TRUE
            180 DATA PRINT,1,"two"
            190 *FX 0
            200 SYS "OS_WriteC",65:S=SUM(a()):SWAP a,b
            210 CIRCLE FILL 100,100,50:RECTANGLE 0,0,10,10:ORIGIN 0,0:MOUSE x,y,z
            220 P."short";INSTR("abc","b");MID$("abc",2);LEFT$("ab",1);RIGHT$("ab",1);STRING$(3,"x")
            230 POINT 1,2:P=POINT(1,2):G$=GET$:K=INKEY(10):E=EOF#F:C=COUNT
            240 ON ERROR PRINT REPORT$:END
            250 [OPT 2:MOV R0,#1:ORR R0,R0,R1:LDMFD R13!,{R0-R3,PC}:]
            260 COLOUR 1:GCOL 0,1:VDU 7:SOUND 1,-15,100,10:BEATS 4:TEMPO 100:VOICES 4:STEREO 1,0
            270 LOCAL x:ELLIPSE 1,2,3,4:FILL 1,2:TINT 1,2:WAIT:QUIT
            280 GOSUB 300:RESTORE 180:TRACE OFF:ON X GOTO 10,20
            290 FOR I=1 TO 10 STEP 2:NEXT:TOP=1:LINE 0,0,1,1:MOVE 0,0:DRAW 1,1:PLOT 69,0,0
            300 RETURN:STOP:LET A$=STR$(1)+CHR$(65):A=ASC("A")+LEN(A$)+VAL("1")+ABS(-1)+SGN(1)+INT(1.5)
            310 OSCLI "cat":CHAIN "x":X=OPENIN("x"):X=OPENUP("x"):X=OPENOUT("x"):CLOSE#X:BPUT#X,1:X=BGET#X
            320 X=EXT#X+ERL+ERR+PI+RND(1)+SIN(1)+COS(1)+TAN(1)+ACS(1)+ASN(1)+ATN(1)+DEG(1)+RAD(1)+EXP(1)+LN(1)+LOG(1)+SQR(1)
            330 X=POS+VPOS+ADVAL(0)+USR(0):CALL 0:WIDTH 0:MODE 12:CLS:CLG:CLEAR
            340 X=EVAL("1"):X=HIMEM:HIMEM=X:LOMEM=X:X=PAGE:PAGE=X:ERROR 1,"x":X=FALSE:X=GET:L$=INKEY$(1):PRINT TAB(1);SPC(1)
            350 COLOUR 1,2,3,4:OVERLAY a$():LIBRARY "x":INSTALL "x":VOICE 1,"x":X=BEAT
            """.trimIndent()
    }
}
