// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.desktop

import arcslop.archimedes.ArcClock
import arcslop.archimedes.ArcKey
import arcslop.archimedes.ArcMachine
import arcslop.archimedes.FloppyDisc
import arcslop.archimedes.HardDisc
import arcslop.archimedes.HostPointer
import arcslop.archimedes.Typist
import arcslop.archimedes.Vidc
import arcslop.debugger.DebugSession
import arcslop.debugger.DebugTarget
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Runs one Archimedes on a dedicated thread in real time, a frame at a time.
 *
 * Only the emulation thread touches the machine. Other threads talk to it
 * through [post] and read the picture through [copyFrame]. With sound on, the
 * blocking audio device sets the pace; without, the thread sleeps to match
 * emulated time to wall time.
 *
 * The CMOS RAM is saved to [cmosFile], if there is one, a few seconds after
 * RISC OS changes it and when the emulator stops. A disc inserted from a file
 * is saved back to it when the drive motor stops, when it is ejected, and when
 * the emulator stops. The hard disc, [hardDisc] in drive :4, is saved to
 * [hardDiscFile] as the CMOS RAM is.
 */
class Emulator(
    private var newMachine: (cmos: ByteArray?) -> ArcMachine,
    private val cmosFile: File?,
    private val soundEnabled: Boolean,
    private val listener: Listener,
    private var hardDisc: HardDisc? = null,
    private val hardDiscFile: File? = null,
) {
    /** Every machine gets the hard disc. */
    private fun createMachine(cmos: ByteArray?): ArcMachine =
        newMachine(cmos).also { it.hdc?.drives?.set(0, hardDisc) }

    interface Listener {
        /** Called on the emulation thread after each frame. */
        fun frameReady(frameCount: Long)

        /** Called on the emulation thread when the machine stops on an error. */
        fun stopped(error: Throwable) {}

        /** Called on the emulation thread when the keyboard's lights change: bit 0 CAPS, 1 NUM, 2 SCROLL. */
        fun ledsChanged(leds: Int) {}

        /** Called on the emulation thread when the disc drive motor starts or stops. */
        fun discMotorChanged(on: Boolean) {}

        /** Called when a changed disc couldn't be written back to [file]. */
        fun discSaveFailed(drive: Int, file: File, error: IOException) {}

        fun pausedChanged(paused: Boolean) {}

        /** Called on the emulation thread when the debugger stops the machine. */
        fun debuggerStopped() {}
    }

    private class Slot(val disc: FloppyDisc, var file: File?, var saved: Long)

    private val commands = ConcurrentLinkedQueue<(ArcMachine) -> Unit>()
    private val frameLock = Any()
    private val published = IntArray(Vidc.WIDTH * Vidc.HEIGHT)
    @Volatile var frameWidth = 832
        private set
    @Volatile var frameHeight = 576
        private set
    private var machine = createMachine(loadCmos())
    private var thread: Thread? = null
    private val slots = arrayOfNulls<Slot>(4)
    private var discMotor = false
    private var leds = -1
    private var cmosSaved = 0L
    private var cmosDirtySince = -1L
    private var hardDiscSaved = hardDisc?.changes ?: 0L
    private var hardDiscDirtySince = -1L
    private var deleteHeldUntil = -1L
    private val typist = Typist()

    /** Breakpoints, stepping and snapshots; only the emulation thread touches it. */
    private val debug = DebugSession({ machine.memc.peekWord(it) }, { machine.memc.frozenView() })

    /** The frame under way, if the debugger stopped the machine partway through it. */
    private var frameUnderWay: Frame? = null

    /** For the debugger window: its requests reach [debug] through the command queue. */
    val debugTarget: DebugTarget = debug.target(
        post = { block -> post { block() } },
        cpu = { machine.cpu },
        setPaused = { paused = it },
    )

    @Volatile private var running = false
    @Volatile var paused = false
    @Volatile var volume = 1f
    @Volatile var frameCount = 0L
        private set

    init {
        startMachine()
    }

    /** A blank CMOS RAM needs RISC OS's defaults: hold DELETE through power-on, as on a new machine. */
    private fun startMachine() {
        val fresh = machine.cmos.data.drop(0x10).all { it == 0.toByte() }
        if (fresh) {
            machine.keyboard.press(ArcKey.DELETE)
            deleteHeldUntil = machine.clock.ticks + 3 * ArcClock.TICKS_PER_SECOND
        }
        machine.cmos.time = ::hostTime
        cmosSaved = machine.cmos.changes
        machine.keyboard.onLedsChanged = null
    }

    fun start() {
        check(thread == null)
        running = true
        thread = Thread(::run, "arc-emulation").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    fun stop() {
        running = false
        thread?.join(1000)
        thread = null
        for (drive in slots.indices) saveDisc(drive)
        saveCmos()
        saveHardDisc()
    }

    /** Run [command] on the emulation thread before the next frame. */
    fun post(command: (ArcMachine) -> Unit) {
        commands += command
    }

    fun press(key: ArcKey) = post {
        it.keyboard.press(key)
        it.keyboardChanged()
    }

    fun release(key: ArcKey) = post {
        it.keyboard.release(key)
        it.keyboardChanged()
    }

    fun releaseAll() = post {
        it.keyboard.releaseAll()
        it.keyboardChanged()
    }

    fun moveMouse(dx: Int, dy: Int) = post {
        it.keyboard.moveMouse(dx, dy)
        it.keyboardChanged()
    }

    /** Where [pointTo] last put the pointer, in frame pixels, or null. */
    private var pointedAt: Pair<Double, Double>? = null

    /**
     * Put the pointer at ([x], [y]) in the picture's pixels, as [copyFrame]
     * gives them. Until RISC OS is up to have it put there, the mouse moves
     * by as much as the host's pointer did.
     */
    fun pointTo(x: Double, y: Double) = post {
        val last = pointedAt
        pointedAt = x to y
        if (!HostPointer.moveTo(it, x, y) && last != null) {
            val dx = (x - last.first).toInt()
            val dy = (y - last.second).toInt()
            // The Archimedes counts y upwards.
            if (dx != 0 || dy != 0) {
                it.keyboard.moveMouse(dx, -dy)
                it.keyboardChanged()
            }
        }
    }

    /**
     * Open the command line (F12) once the desktop is up, and type [text];
     * characters that can't be typed are skipped.
     */
    fun typeAtCommandLine(text: String) = post { typeAtCommandLine(typist, it, text) }

    /**
     * Like [typeAtCommandLine], and sets [breakpoints] once the command line
     * is open: Wimp tasks share the application space at &8000, so a breakpoint
     * there set any earlier would stop in another task.
     */
    fun typeAtCommandLine(text: String, breakpoints: List<Int>) = post { machine ->
        typeAtCommandLine(typist, machine, text) { for (address in breakpoints) debug.debugger.setBreakpoint(address) }
    }

    /** Set or clear a breakpoint, as for --break; the debugger window has [debugTarget]. */
    fun setBreakpoint(address: Int, on: Boolean) = debugTarget.setBreakpoint(address, on)

    /** Type [text] now, as if at the keyboard. */
    fun type(text: String) = post { typist.enqueue(text) }

    /** The reset button: RISC OS restarts, keeping its memory. */
    fun reset() = post { it.reset() }

    /** Switch off and on: fresh RAM and chips. The CMOS RAM and the discs stay. */
    fun powerCycle() = post { restart(it) }

    /**
     * Switch off, and on again as the machine [newMachine] makes, with
     * [hardDisc] in drive :4. The CMOS RAM and the floppies stay.
     */
    fun changeMachine(newMachine: (cmos: ByteArray?) -> ArcMachine, hardDisc: HardDisc?) = post {
        saveHardDisc()
        this.newMachine = newMachine
        this.hardDisc = hardDisc
        hardDiscSaved = hardDisc?.changes ?: 0L
        hardDiscDirtySince = -1
        restart(it)
    }

    private fun restart(old: ArcMachine) {
        typist.cancel(old)
        saveCmos()
        val cmos = machine.cmos.data.copyOf()
        machine = createMachine(cmos).also { fresh ->
            for (drive in slots.indices) fresh.fdc.drives[drive] = slots[drive]?.disc
        }
        frameUnderWay = null
        startMachine()
        paused = false
    }

    fun insertDisc(drive: Int, disc: FloppyDisc, file: File?) = post {
        saveDisc(drive)
        slots[drive] = Slot(disc, file, disc.changes)
        it.fdc.drives[drive] = disc
    }

    fun ejectDisc(drive: Int) = post {
        saveDisc(drive)
        slots[drive] = null
        it.fdc.drives[drive] = null
    }

    fun setWriteProtected(drive: Int, on: Boolean) = post { slots[drive]?.disc?.writeProtected = on }

    /** Write the disc in [drive] to [file] and keep saving there; [done] gets null or the error. */
    fun saveDiscAs(drive: Int, file: File, done: (IOException?) -> Unit) = post {
        val slot = slots[drive]
        if (slot == null) {
            done(IOException("There is no disc in drive $drive."))
            return@post
        }
        try {
            file.writeBytes(slot.disc.toImage())
            slot.file = file
            slot.saved = slot.disc.changes
            done(null)
        } catch (e: IOException) {
            done(e)
        }
    }

    private fun saveDisc(drive: Int) {
        val slot = slots[drive] ?: return
        val file = slot.file ?: return
        if (slot.disc.changes == slot.saved) return
        slot.saved = slot.disc.changes
        try {
            file.writeBytes(slot.disc.toImage())
        } catch (e: IOException) {
            slot.file = null
            listener.discSaveFailed(drive, file, e)
        }
    }

    private fun saveHardDisc() {
        val disc = hardDisc ?: return
        val file = hardDiscFile ?: return
        if (disc.changes == hardDiscSaved) return
        hardDiscSaved = disc.changes
        try {
            file.writeBytes(disc.data)
        } catch (e: IOException) {
            listener.discSaveFailed(4, file, e)
        }
    }

    private fun loadCmos(): ByteArray? = try {
        cmosFile?.takeIf { it.isFile }?.readBytes()
    } catch (e: IOException) {
        System.err.println("Couldn't read ${cmosFile?.path}: ${e.message}")
        null
    }

    private fun saveCmos() {
        val file = cmosFile ?: return
        if (machine.cmos.changes == cmosSaved && file.isFile) return
        cmosSaved = machine.cmos.changes
        try {
            file.absoluteFile.parentFile?.mkdirs()
            file.writeBytes(machine.cmos.data)
        } catch (e: IOException) {
            System.err.println("Couldn't save the CMOS RAM to ${file.path}: ${e.message}")
        }
    }

    /** The picture: copies it into [destination] and returns its width and height. */
    fun copyFrame(destination: IntArray): Pair<Int, Int> {
        synchronized(frameLock) {
            published.copyInto(destination)
            return frameWidth to frameHeight
        }
    }

    private fun run() {
        val audio = if (soundEnabled) AudioOutput.open(SAMPLE_RATE, SAMPLE_RATE / 15) else null
        try {
            runWith(audio)
        } finally {
            audio?.close()
        }
    }

    private fun runWith(audio: AudioOutput?) {
        val samples = FloatArray(SAMPLE_RATE / 5 * 2)
        var soundMachine: ArcMachine? = null
        var paceStart = System.nanoTime()
        var paceTicks = 0L
        var reportedPaused = false
        while (running) {
            while (true) commands.poll()?.invoke(machine) ?: break
            if (audio != null && machine !== soundMachine) {
                machine.vidc.startSampling(SAMPLE_RATE, samples.size / 2)
                soundMachine = machine
            }
            val isPaused = paused
            if (isPaused != reportedPaused) {
                reportedPaused = isPaused
                listener.pausedChanged(isPaused)
                debug.pausedChanged(isPaused)
            }
            debug.tick(machine.cpu, isPaused, frameCount)
            if (isPaused) {
                Thread.sleep(10)
                paceStart = System.nanoTime()
                paceTicks = 0
                continue
            }
            val elapsed = try {
                runFrame()
            } catch (e: Exception) {
                paused = true
                listener.stopped(e)
                continue
            }
            if (audio != null) {
                audio.write(samples, soundMachine!!.vidc.drainSamples(samples), volume)
                continue
            }
            paceTicks += elapsed
            val ahead = paceStart + paceTicks * 1000 / 24 - System.nanoTime()
            if (ahead > 0) {
                Thread.sleep(ahead / 1_000_000, (ahead % 1_000_000).toInt())
            } else if (ahead < -100_000_000) {
                paceStart = System.nanoTime()
                paceTicks = 0
            }
        }
    }

    /**
     * Runs one frame and publishes the picture, or runs until the debugger
     * stops the machine partway through; returns the elapsed ticks. A frame the
     * debugger stopped is finished on the next call.
     */
    private fun runFrame(): Long {
        val machine = machine
        val frame = frameUnderWay ?: Frame(machine.clock.ticks).also { typist.update(machine) }
        val before = machine.clock.ticks
        val cpu = machine.cpu
        val debug = debug
        val finished = runFrame(machine, frame, { debug.shouldStop(cpu) }, { debug.stepped(cpu) })
        if (!finished) {
            frameUnderWay = frame
            paused = true
            // Show the picture as far as it has got.
            publish(machine)
            listener.debuggerStopped()
            return machine.clock.ticks - before
        }
        frameUnderWay = null
        val elapsed = machine.clock.ticks - before
        publish(machine)
        listener.frameReady(++frameCount)
        housekeeping(machine)
        return elapsed
    }

    private fun publish(machine: ArcMachine) {
        synchronized(frameLock) {
            machine.vidc.pixels.copyInto(published)
            frameWidth = machine.vidc.frameWidth
            frameHeight = machine.vidc.frameHeight
        }
    }

    private fun housekeeping(machine: ArcMachine) {
        if (deleteHeldUntil in 0..machine.clock.ticks) {
            deleteHeldUntil = -1
            machine.keyboard.release(ArcKey.DELETE)
            machine.keyboardChanged()
        }
        if (machine.keyboard.leds != leds) {
            leds = machine.keyboard.leds
            listener.ledsChanged(leds)
        }
        val motor = machine.fdc.motorOn
        if (motor != discMotor) {
            discMotor = motor
            listener.discMotorChanged(motor)
            if (!motor) for (drive in slots.indices) saveDisc(drive)
        }
        // Save the CMOS RAM once it has been quiet for a couple of seconds.
        if (machine.cmos.changes != cmosSaved) {
            if (cmosDirtySince < 0) cmosDirtySince = frameCount
            if (frameCount - cmosDirtySince > 100) {
                saveCmos()
                cmosDirtySince = -1
            }
        }
        // And the hard disc likewise.
        val hardDisc = hardDisc
        if (hardDisc != null && hardDisc.changes != hardDiscSaved) {
            if (hardDiscDirtySince < 0) hardDiscDirtySince = frameCount
            if (frameCount - hardDiscDirtySince > 100) {
                saveHardDisc()
                hardDiscDirtySince = -1
            }
        }
    }

    /** A frame under way: when it started, and the flyback count to wait past. */
    class Frame(val start: Long) {
        var frames = -1L
    }

    companion object {
        const val SAMPLE_RATE = 48_000
        const val MIN_FRAME_TICKS = 15L * ArcClock.TICKS_PER_SECOND / 1000
        const val MAX_FRAME_TICKS = 40L * ArcClock.TICKS_PER_SECOND / 1000

        /**
         * Runs one frame: at least 15 ms, then on to the next vertical flyback,
         * so at 50 Hz each frame is one field; never more than 40 ms.
         */
        fun runFrame(machine: ArcMachine): Long {
            val frame = Frame(machine.clock.ticks)
            runFrame(machine, frame)
            return machine.clock.ticks - frame.start
        }

        /**
         * Runs [frame] to its end, as above, asking [shouldStop] before each
         * step and telling [stepped] after: for a debugger. True means the
         * frame is done; false means [shouldStop] stopped it, and the same
         * [frame] can be run on later.
         */
        fun runFrame(
            machine: ArcMachine,
            frame: Frame,
            shouldStop: (() -> Boolean)? = null,
            stepped: () -> Unit = {},
        ): Boolean {
            while (true) {
                val elapsed = machine.clock.ticks - frame.start
                if (elapsed >= MIN_FRAME_TICKS) {
                    if (frame.frames < 0) frame.frames = machine.vidc.frames else if (machine.vidc.frames != frame.frames) return true
                }
                if (elapsed >= MAX_FRAME_TICKS) return true
                if (shouldStop != null) {
                    if (shouldStop()) return false
                    machine.step()
                    stepped()
                } else {
                    machine.step()
                }
            }
        }

        /** The host's local time for the clock chip. */
        fun hostTime(): IntArray {
            val now = java.time.LocalDateTime.now()
            return intArrayOf(
                now.year, now.monthValue, now.dayOfMonth, now.dayOfWeek.value % 7,
                now.hour, now.minute, now.second, now.nano / 10_000_000,
            )
        }
    }
}
