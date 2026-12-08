// SPDX-FileCopyrightText: 2026 The Arcslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package arcslop.archimedes

/**
 * VIDC, the video and sound controller. It has no address of its own: a word
 * written anywhere in `&3400000-&35FFFFF` carries the register in bits 24-31
 * and the value in bits 0-23.
 *
 * | Register | Contents |
 * |---|---|
 * | `&00`-`&3C` | The 16 logical colours: 4 bits each of red, green, blue |
 * | `&40` | The border colour |
 * | `&44`-`&4C` | Pointer colours 1-3 |
 * | `&60`-`&7C` | Stereo position of each sound channel |
 * | `&80`-`&BC` | Display timing: horizontal, then vertical |
 * | `&C0` | Sound sample period |
 * | `&E0` | Control: pixel clock, bits per pixel, interlace |
 *
 * **Picture.** VIDC counts pixels along each line and lines down each frame,
 * and shows border, display or the pointer as the timing registers say. The
 * picture is built a line at a time, at the start of the line, from the bytes
 * MEMC's video DMA hands over: palette changes during a line take effect on
 * the next. The register conversions follow MAME's `acorn_vidc.cpp`; the
 * horizontal display start and end include a delay that depends on the bits
 * per pixel. Vertical flyback starts at the end of the display: VIDC's flyback
 * output rises, which interrupts through IOC, and MEMC reloads the screen
 * pointer. Frames are woven into [pixels] the way a monitor would show them:
 * an 8 MHz pixel clock's pixels doubled across, and frames of fewer than 400
 * lines with each line drawn twice.
 *
 * **Sound.** Every sample period VIDC takes the next byte from its FIFO and
 * puts it on the next of its eight channels in turn, each with its own stereo
 * position. An empty FIFO asks MEMC for four more words. Bytes are logarithmic:
 * bit 0 the sign, bits 5-7 the chord and bits 1-4 the step.
 */
class Vidc(private val clock: ArcClock, private val memc: Memc, private val ioc: Ioc) {
    private val palette = IntArray(16)
    private var border = 0
    private val cursorColours = IntArray(3)
    private val stereo = IntArray(8) { 4 }
    private var soundPeriod = 0
    private var control = 0

    // Timing, converted to pixels and lines as MAME does.
    private val rawHorizontal = IntArray(8)
    private var hTotal = 0
    private var hBorderStart = 0
    private var hBorderEnd = 0
    private var hCursorStart = 0
    private var vTotal = 0
    private var vBorderStart = 0
    private var vDisplayStart = 0
    private var vDisplayEnd = 0
    private var vBorderEnd = 0
    private var vCursorStart = 0
    private var vCursorEnd = 0

    private val bitsPerPixel get() = 1 shl ((control ushr 2) and 3)
    private val pixelClock get() = control and 3

    private val hDisplayStart get() = rawHorizontal[3] * 2 + DISPLAY_DELAY[(control ushr 2) and 3]
    private val hDisplayEnd get() = rawHorizontal[4] * 2 + DISPLAY_DELAY[(control ushr 2) and 3]

    /** The latest whole frame, [frameWidth] by [frameHeight], in rows of [WIDTH]. */
    val pixels = IntArray(WIDTH * HEIGHT)
    private val drawing = IntArray(WIDTH * HEIGHT)
    var frameWidth = 640
        private set
    var frameHeight = 512
        private set

    /** Where the display area (the picture inside the border) is in the latest frame, in its pixels. */
    var displayLeft = 0
        private set
    var displayTop = 0
        private set
    var displayWidth = 640
        private set
    var displayHeight = 512
        private set

    /** Completed frames since power-on. */
    var frames = 0L
        private set

    private var line = 0
    private var nextLine = 0L
    private val lineBytes = IntArray(WIDTH)
    private val cursorBytes = IntArray(8)

    // Sound.
    private val fifo = IntArray(16)
    private var fifoCount = 0
    private val soundWords = IntArray(4)
    private var channel = 0
    private var nextByteTime = 0L
    private var sampleRate = 0
    private var ticksPerSample = 0L
    private var nextSampleTime = 0L
    private var sumLeft = 0f
    private var sumRight = 0f
    private var sumCount = 0
    private var lastLeft = 0f
    private var lastRight = 0f
    private var samples = FloatArray(0)
    private var sampleCount = 0

    init {
        clock.schedule(0)
    }

    fun write(data: Int) {
        val register = (data ushr 24) and 0xFC
        val value = data and 0xFFFFFF
        when (register) {
            in 0x00..0x3C -> palette[register ushr 2] = value and 0x1FFF
            0x40 -> border = value and 0x1FFF
            0x44, 0x48, 0x4C -> cursorColours[(register - 0x44) ushr 2] = value and 0x1FFF
            in 0x60..0x7C -> stereo[((register - 0x60) ushr 2) + 7 and 7] = value and 7
            in 0x80..0xBC -> writeTiming((register - 0x80) ushr 2, value)
            0xC0 -> soundPeriod = value and 0xFF
            0xE0 -> control = value and 0xFFFF
        }
    }

    private fun writeTiming(index: Int, value: Int) {
        val raw = (value ushr 14) and 0x3FF
        when (index) {
            0 -> hTotal = raw * 2 + 2
            2 -> hBorderStart = raw * 2 + 1
            3, 4 -> rawHorizontal[index] = raw
            5 -> hBorderEnd = raw * 2 + 1
            6 -> hCursorStart = ((value ushr 13) and 0x7FF) + 6
            8 -> vTotal = raw + 1
            10 -> vBorderStart = raw + 1
            11 -> vDisplayStart = raw + 1
            12 -> vDisplayEnd = raw + 1
            13 -> vBorderEnd = raw + 1
            14 -> vCursorStart = raw + 1
            15 -> vCursorEnd = raw + 1
        }
    }

    /** The colour of palette entry [entry] (or the border, or a pointer colour) as 0xRRGGBB. */
    private fun rgb(entry: Int): Int {
        val r = entry and 0xF
        val g = (entry ushr 4) and 0xF
        val b = (entry ushr 8) and 0xF
        return (r * 17 shl 16) or (g * 17 shl 8) or (b * 17)
    }

    /** An 8-bit pixel: the palette gives the low bits of each gun, the pixel the high ones. */
    private fun rgb8(pixel: Int): Int {
        val entry = palette[pixel and 0xF]
        val r = (entry and 0x7) or ((pixel and 0x10) ushr 1)
        val g = ((entry ushr 4) and 0x3) or ((pixel and 0x60) ushr 3)
        val b = ((entry ushr 8) and 0x7) or ((pixel and 0x80) ushr 4)
        return (r * 17 shl 16) or (g * 17 shl 8) or (b * 17)
    }

    private val timingValid: Boolean
        get() = hTotal >= 64 && vTotal >= 16 && hBorderEnd > hBorderStart && vBorderEnd > vBorderStart

    /** Line length in ticks of the 24 MHz clock. */
    private fun lineTicks(): Long = if (timingValid) hTotal.toLong() * TICKS_PER_TWO_PIXELS[pixelClock] / 2 else DEFAULT_LINE_TICKS

    /** Catch up to the clock: lines of picture, and sound. */
    fun update() {
        val now = clock.ticks
        while (now >= nextLine) {
            startLine()
            nextLine += lineTicks()
        }
        clock.schedule(nextLine)
        updateSound(now)
    }

    private fun startLine() {
        val total = if (timingValid) vTotal else DEFAULT_LINES
        line++
        if (line >= total) line = 0
        if (!timingValid) {
            if (line == 0) flyback()
            return
        }
        if (line == vDisplayEnd) flyback()
        if (line == vDisplayStart) ioc.setIr(false)
        if (line in vBorderStart until vBorderEnd) drawLine()
    }

    private fun flyback() {
        ioc.setIr(true)
        memc.flyback()
        publishFrame()
        frames++
    }

    private val doubleLines get() = vBorderEnd - vBorderStart < 400
    private val doublePixels get() = pixelClock == 0

    private fun drawLine() {
        val repeat = if (doubleLines) 2 else 1
        val row = (line - vBorderStart) * repeat
        if (row + repeat > HEIGHT) return
        val xScale = if (doublePixels) 2 else 1
        val left = hBorderStart
        val right = minOf(hBorderEnd, left + WIDTH / xScale)
        val displayStart = hDisplayStart
        val displayEnd = hDisplayEnd
        val display = line in vDisplayStart until vDisplayEnd && displayEnd > displayStart
        val bits = bitsPerPixel
        if (display) {
            val count = ((displayEnd - displayStart) * bits + 7) / 8
            for (i in 0 until minOf(count, lineBytes.size)) lineBytes[i] = if (memc.videoDma) memc.videoByte() else 0
        }
        val cursor = line in vCursorStart until vCursorEnd
        if (cursor) for (i in 0..7) cursorBytes[i] = memc.cursorByte()
        val borderColour = rgb(border)
        val base = row * WIDTH
        val mask = (1 shl bits) - 1
        val perByte = 8 / bits
        for (x in left until right) {
            var colour = borderColour
            if (display && x >= displayStart && x < displayEnd) {
                val p = x - displayStart
                val byteIndex = p / perByte
                val value = if (byteIndex < lineBytes.size) (lineBytes[byteIndex] ushr ((p % perByte) * bits)) and mask else 0
                colour = if (bits == 8) rgb8(value) else rgb(palette[value])
            }
            if (cursor && x >= hCursorStart && x < hCursorStart + 32) {
                val p = x - hCursorStart
                val value = (cursorBytes[p ushr 2] ushr ((p and 3) * 2)) and 3
                if (value != 0) colour = rgb(cursorColours[value - 1])
            }
            val out = base + (x - left) * xScale
            drawing[out] = colour
            if (xScale == 2) drawing[out + 1] = colour
        }
        if (repeat == 2) drawing.copyInto(drawing, base + WIDTH, base, base + (right - left) * xScale)
    }

    private fun publishFrame() {
        if (timingValid) {
            val xScale = if (doublePixels) 2 else 1
            frameWidth = minOf((hBorderEnd - hBorderStart) * xScale, WIDTH)
            frameHeight = minOf((vBorderEnd - vBorderStart) * (if (doubleLines) 2 else 1), HEIGHT)
            val yScale = if (doubleLines) 2 else 1
            displayLeft = (hDisplayStart - hBorderStart) * xScale
            displayTop = (vDisplayStart - vBorderStart) * yScale
            displayWidth = (hDisplayEnd - hDisplayStart) * xScale
            displayHeight = (vDisplayEnd - vDisplayStart) * yScale
            drawing.copyInto(pixels)
        } else {
            pixels.fill(0)
        }
    }

    // ---------------------------------------------------------------- sound

    /** Start collecting stereo samples at [rate] per second; [capacity] stereo pairs are kept. */
    fun startSampling(rate: Int, capacity: Int) {
        sampleRate = rate
        ticksPerSample = ArcClock.TICKS_PER_SECOND / rate
        nextSampleTime = clock.ticks + ticksPerSample
        samples = FloatArray(capacity * 2)
        sampleCount = 0
    }

    /** Move the samples so far into [into], left and right interleaved; returns the number of pairs. */
    fun drainSamples(into: FloatArray): Int {
        val count = minOf(sampleCount, into.size / 2)
        samples.copyInto(into, 0, 0, count * 2)
        samples.copyInto(samples, 0, count * 2, sampleCount * 2)
        sampleCount -= count
        return count
    }

    private fun updateSound(now: Long) {
        val playing = memc.soundDma && soundPeriod > 0
        val period = (soundPeriod + 2L) * ArcClock.TICKS_PER_MICROSECOND
        if (!playing) nextByteTime = now
        while (true) {
            val byteDue = playing && nextByteTime <= now
            val sampleDue = sampleRate > 0 && nextSampleTime <= now
            if (!byteDue && !sampleDue) break
            if (byteDue && (!sampleDue || nextByteTime <= nextSampleTime)) {
                playByte()
                nextByteTime += period
            } else {
                emitSample()
                nextSampleTime += ticksPerSample
            }
        }
    }

    private fun playByte() {
        if (fifoCount == 0) {
            memc.soundWords(soundWords)
            for (i in 0..15) fifo[15 - i] = (soundWords[i ushr 2] ushr ((i and 3) * 8)) and 0xFF
            fifoCount = 16
        }
        val byte = fifo[--fifoCount]
        val slot = channel
        channel = (channel + 1) and 7
        if (sampleRate == 0) return
        val value = LOG_TABLE[byte]
        val left = LEFT_SHARE[stereo[slot]]
        sumLeft += value * left
        sumRight += value * (1f - left)
        sumCount++
    }

    private fun emitSample() {
        if (sumCount > 0) {
            // The channels take turns on the DAC, so the output is their average.
            lastLeft = sumLeft / sumCount
            lastRight = sumRight / sumCount
        } else if (!memc.soundDma) {
            lastLeft = 0f
            lastRight = 0f
        }
        sumLeft = 0f
        sumRight = 0f
        sumCount = 0
        if (sampleCount * 2 + 1 < samples.size) {
            samples[sampleCount * 2] = lastLeft
            samples[sampleCount * 2 + 1] = lastRight
            sampleCount++
        }
    }

    companion object {
        const val WIDTH = 1280
        const val HEIGHT = 1024

        /** Display start and end lag by this many pixels for 1, 2, 4 and 8 bits per pixel (MAME). */
        private val DISPLAY_DELAY = intArrayOf(19, 11, 7, 5)

        /** Ticks of 24 MHz for two pixels at 8, 12, 16 and 24 MHz. */
        private val TICKS_PER_TWO_PIXELS = intArrayOf(6, 4, 3, 2)

        /** Before RISC OS programs VIDC: 64 µs lines, 312 to a frame. */
        private const val DEFAULT_LINE_TICKS = 64L * ArcClock.TICKS_PER_MICROSECOND
        private const val DEFAULT_LINES = 312

        /** The share of a channel that goes left, for each stereo position (MAME). */
        private val LEFT_SHARE = floatArrayOf(9f, 18f, 15f, 12f, 9f, 6f, 3f, 0f).map { it / 18f }.toFloatArray()

        /** Logarithmic sample bytes to -1..1: bit 0 sign, bits 5-7 chord, bits 1-4 step. */
        val LOG_TABLE = FloatArray(256) { raw ->
            val chord = raw ushr 5
            val step = (raw and 0x1E) ushr 1
            val magnitude = ((16 + step) shl chord) - 16
            (if (raw and 1 != 0) -magnitude else magnitude) / 4096f
        }
    }
}
