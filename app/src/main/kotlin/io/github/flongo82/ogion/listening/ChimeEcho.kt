package io.github.flongo82.ogion.listening

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Follows Ogion's last sound in the microphone: tells, audio chunk after audio chunk, how far it
 * reaches ([end]: what comes before goes to no agent) and removes it from the remaining audio
 * ([clean]).
 *
 * The sound is recognized from the sound itself, not from the clock: on 2026-12-10 the reopen chime
 * reached the microphone 130-230 ms after it started (the Samsung speaker turns on late for short
 * sounds), and ended up in front of the "sì" sent to Home Assistant. Throwing away whole 100 ms
 * chunks, then, removed the start of a "sì" said right after the chime, and Home Assistant
 * understood "Grazie".
 *
 * A note begins where one of its frequencies makes up almost all of the volume ([MIN_SHARE]): voice
 * does not, its volume is split among many harmonics. It continues while the frequency still makes
 * up a good part of the volume ([TAIL_SHARE]: the tail fading out), but not beyond the length of
 * the sound plus [TAIL_MS] from its start: a vowel that resembles it does not eat the voice. The
 * windows searched straddle the boundary between two audio chunks: on 2026-12-11 the end of a note
 * that fell 10 ms after the boundary was not recognized, reached Home Assistant and became a
 * "Grazie.".
 *
 * Voice said over the end of the note is not thrown away: on 2026-12-11 "lascia stare" (leave it)
 * and "annulla" (cancel), started while the note was still playing, arrived without their start
 * ("Grazie.", "nulla"). Where the note can play, only the note is removed, in [HOP] blocks: for
 * each note a sine and a cosine with a volume that can rise, fall or curve within the block
 * ([NoteFit]). What is left is the residual; if it is loud for two blocks in a row, it is voice
 * ([VOICE_MIN_RMS], [VOICE_SHARE]): the cut ends there and, for this sound, no others are made. On
 * the notes recorded from the phone on 2026-12-10 the residual was around 2-5% of the volume,
 * except in the onset of the note, where the volume rises suddenly: there voice is not looked for
 * ([ONSET_SKIP]).
 */
class ChimeEcho {
    private var frequencies: List<Double> = emptyList()
    private var fit: NoteFit? = null
    private var maxSamples = 0
    /** For how many more samples to look for the sound that is about to start. */
    private var listenLeft = 0
    /** Where the note started, relative to the current chunk (negative if earlier), if it is still heard. */
    private var onset: Int? = null
    /** Where the first note of the sound was heard, likewise: the maximum length counts from there. */
    private var first: Int? = null
    /** Up to where, relative to the current chunk, voice is not sought: the onset of the last note. */
    private var skipUntil = 0
    /** True when voice has already been heard over the sound: from then on nothing more is cut. */
    private var voiceHeard = false
    /** The end of the previous chunk: the windows pass over it again with the start of the new one. */
    private val history = ShortArray(WINDOW - HOP)
    private var historySize = 0
    private var cleaned = ShortArray(CHUNK_SAMPLES)
    private var cleanedChunk = false

    /** A sound just started: its notes, how long it lasts and how soon it begins. */
    fun expect(frequencies: Collection<Double>, lengthMs: Int, delayMs: Int = 0) {
        this.frequencies = frequencies.filter { it > 0 }.distinct()
        fit = this.frequencies.takeIf { it.isNotEmpty() }?.let(::NoteFit)
        maxSamples = (lengthMs + TAIL_MS) * SAMPLE_RATE / 1000
        listenLeft = (delayMs + lengthMs + LISTEN_MS) * SAMPLE_RATE / 1000
        onset = null
        first = null
        skipUntil = 0
        voiceHeard = false
        historySize = 0
    }

    /**
     * How far the sound reaches in [samples], 0 if it is not heard. It is searched in [WINDOW]
     * windows that overlap ([HOP]); in the last one in which the note is heard, the end is the last
     * quarter in which it is still heard alone: after it there may be voice, and that must be kept.
     * If the voice begins earlier, over the note, the cut ends where the voice begins. Also
     * prepares [clean].
     */
    fun end(samples: ShortArray, count: Int): Int {
        cleanedChunk = false
        val fit = fit
        val soundLeft = first.let { it != null && it + maxSamples > 0 }
        if (fit == null || (listenLeft <= 0 && onset == null && !soundLeft)) {
            historySize = 0
            return 0
        }
        // The audio to look at: the end of the previous chunk, then this one. The saved positions are
        // in the current chunk.
        val shift = historySize
        val audio = ShortArray(shift + count)
        history.copyInto(audio, 0, 0, shift)
        samples.copyInto(audio, shift, 0, count)
        var last = -1
        var start = 0
        while (start + WINDOW <= audio.size) {
            val share = share(audio, start, WINDOW, frequencies)
            val inTime = first.let { it == null || start + WINDOW - HOP - (it + shift) <= maxSamples }
            if (onset == null) {
                if (share >= MIN_SHARE && inTime) {
                    onset = start - shift
                    if (first == null) first = start - shift
                    skipUntil = start - shift + ONSET_SKIP
                    last = start
                }
            } else if (share >= TAIL_SHARE && inTime) {
                last = start
            } else {
                onset = null
            }
            start += HOP
        }
        var cut = 0
        if (last >= 0 && !voiceHeard) {
            val quarter = (WINDOW / HOP - 1 downTo 0).firstOrNull { q ->
                share(audio, last + q * HOP, HOP, frequencies, END_MIN_RMS) >= TAIL_SHARE
            } ?: (WINDOW / HOP / 2 - 1)
            val noteEnd = last + (quarter + 1) * HOP
            val voice = voiceStart(audio, fit, shift, noteEnd)
            if (voice != null) voiceHeard = true
            cut = (voice ?: noteEnd) - shift
        }
        clean(samples, count, fit)
        // For the next chunk: positions move back, the end of this one becomes the history.
        onset = onset?.let { it - count }
        first = first?.let { it - count }
        skipUntil -= count
        listenLeft -= count
        historySize = minOf(history.size, audio.size)
        audio.copyInto(history, 0, audio.size - historySize, audio.size)
        return cut.coerceIn(0, count)
    }

    /** The chunk just passed to [end], without the sound: if there was nothing to remove, [samples] itself. */
    fun clean(samples: ShortArray): ShortArray = if (cleanedChunk) cleaned else samples

    /**
     * Where voice begins over the note, in [audio] before [noteEnd]: the first of two [HOP] blocks
     * in a row in which, with the note removed, enough volume remains. Null if there is none.
     */
    private fun voiceStart(audio: ShortArray, fit: NoteFit, shift: Int, noteEnd: Int): Int? {
        val from = maxOf(0, (first ?: return null) + shift, skipUntil + shift)
        var block = from + (HOP - from % HOP) % HOP
        var previous: Int? = null
        while (block < noteEnd + HOP && block + HOP <= audio.size) {
            val rest = fit.rest(audio, block, HOP, null)
            if (rest >= VOICE_MIN_RMS && rest >= VOICE_SHARE * rms(audio, block, HOP)) {
                if (previous != null) return previous
                previous = block
            } else {
                previous = null
            }
            block += HOP
        }
        return null
    }

    /**
     * Removes the note from the [HOP] blocks of [samples] where it can play: from the first note,
     * for the length of the sound and its tail.
     */
    private fun clean(samples: ShortArray, count: Int, fit: NoteFit) {
        val from = first ?: return
        val until = minOf(from + maxSamples, count)
        if (until <= 0 || from >= count) return
        if (cleaned.size < count) cleaned = ShortArray(count)
        samples.copyInto(cleaned, 0, 0, count)
        var block = if (from <= 0) 0 else from - from % HOP
        while (block < until) {
            val length = minOf(HOP, count - block)
            if (length >= HOP / 2) fit.rest(samples, block, length, cleaned)
            block += HOP
        }
        cleanedChunk = true
    }

    /**
     * The notes in a block of audio: for each frequency a sine and a cosine, with a volume that
     * rises, falls or curves (the onset and end of the note, the tail in the room). Least squares
     * tell how much of it there is; the residual is what is not note. The curve is for the end of
     * the note, which falls suddenly inside a block: with a linear-only volume, on the notes
     * recorded on 2026-12-10 twice as much remained there (up to 400), and those 50 ms come back in
     * front of voice that starts loud.
     */
    private class NoteFit(private val frequencies: List<Double>) {
        private val size = frequencies.size * TERMS
        private val equations = Array(size) { DoubleArray(size + 1) }
        private val basis = Array(size) { DoubleArray(HOP) }
        private val amounts = DoubleArray(size)

        /**
         * The volume of what remains with the notes removed, in the block [start, start + length);
         * if [into] is given, the residual is written there.
         */
        fun rest(samples: ShortArray, start: Int, length: Int, into: ShortArray?): Double {
            val center = (length - 1) / 2.0
            frequencies.forEachIndexed { n, frequency ->
                val step = 2 * PI * frequency / SAMPLE_RATE
                for (j in 0 until length) {
                    val s = sin(step * j)
                    val c = cos(step * j)
                    val u = (j - center) / length
                    basis[TERMS * n][j] = s
                    basis[TERMS * n + 1][j] = c
                    basis[TERMS * n + 2][j] = u * s
                    basis[TERMS * n + 3][j] = u * c
                    basis[TERMS * n + 4][j] = u * u * s
                    basis[TERMS * n + 5][j] = u * u * c
                }
            }
            for (a in 0 until size) {
                for (b in a until size) {
                    var sum = 0.0
                    for (j in 0 until length) sum += basis[a][j] * basis[b][j]
                    equations[a][b] = sum
                    equations[b][a] = sum
                }
                var right = 0.0
                for (j in 0 until length) right += basis[a][j] * samples[start + j]
                equations[a][size] = right
            }
            if (!solve()) return rms(samples, start, length)
            var energy = 0.0
            for (j in 0 until length) {
                var note = 0.0
                for (a in 0 until size) note += amounts[a] * basis[a][j]
                val rest = samples[start + j] - note
                energy += rest * rest
                into?.set(start + j, rest.coerceIn(Short.MIN_VALUE.toDouble(), Short.MAX_VALUE.toDouble()).toInt().toShort())
            }
            return sqrt(energy / length)
        }

        /**
         * Gaussian elimination with pivoting on [equations], result in [amounts]; false if the
         * block is not enough to tell anything.
         */
        private fun solve(): Boolean {
            for (column in 0 until size) {
                val pivot = (column until size).maxBy { abs(equations[it][column]) }
                if (abs(equations[pivot][column]) < 1e-6) return false
                val swap = equations[pivot]
                equations[pivot] = equations[column]
                equations[column] = swap
                for (row in column + 1 until size) {
                    val factor = equations[row][column] / equations[column][column]
                    for (k in column..size) equations[row][k] -= factor * equations[column][k]
                }
            }
            for (row in size - 1 downTo 0) {
                var sum = equations[row][size]
                for (k in row + 1 until size) sum -= equations[row][k] * amounts[k]
                amounts[row] = sum / equations[row][row]
            }
            return true
        }

        private companion object {
            /** For each frequency: sine and cosine, times 1, times the position in the block and its square. */
            const val TERMS = 6
        }
    }

    companion object {
        /** 50 ms windows: a 60-90 ms note fills at least one. */
        const val WINDOW = SAMPLE_RATE / 20

        /** How far a window moves to the next one: the end of the note is found to within 12.5 ms. */
        const val HOP = WINDOW / 4

        /** Below this volume it does not count: it is the room's background. */
        const val MIN_RMS = 200.0

        /**
         * How much of the volume must come from a single note for it to begin, from 0 to 1. On the
         * 2026-12-10 recordings the notes were between 0.8 and 1, the voice windows below 0.75.
         */
        const val MIN_SHARE = 0.75

        /** How much suffices for a note already begun to continue: the tail, fading out in the room. */
        const val TAIL_SHARE = 0.5

        /**
         * How long the tail can last beyond the sound, from its start in the microphone (even with
         * several notes and pauses).
         */
        const val TAIL_MS = 150

        /** How long, after the sound ends, to wait for it to reach the microphone: the longest delay seen, with margin. */
        const val LISTEN_MS = 600

        /**
         * With the note removed, how much volume must remain in a [HOP] block for it to be voice.
         * On the notes recorded on 2026-12-10 the residual reaches 260 both where the note is
         * steady and at its end (with a linear-only volume, 450 at the end); voice over a note is
         * from 500 up.
         */
        const val VOICE_MIN_RMS = 400.0

        /**
         * And how much of the block's volume: where the note is steady the residual is 2-5%, voice
         * over it more.
         */
        const val VOICE_SHARE = 0.1

        /**
         * For how long, from the start of the window in which a note is heard, not to look for
         * voice: the onset of the note, which rises in 10 ms in the microphone, is not explained
         * well and leaves a strong residual for 25 ms. Whoever replies to the note starts speaking
         * later, at most over its end.
         */
        const val ONSET_SKIP = WINDOW + HOP

        /**
         * In the last window in which the note is heard, the volume below which a quarter no longer
         * counts. Lower than [MIN_RMS]: the end of the note falls in 15 ms down to the tail in the
         * room, and on the notes recorded on 2026-12-10 its last milliseconds, below 200, stayed
         * outside the cut.
         */
        const val END_MIN_RMS = 50.0

        /** How much of the window's volume comes from the loudest note of [frequencies], 0 to 1; 0 if below [minRms]. */
        internal fun share(
            samples: ShortArray, start: Int, length: Int, frequencies: Collection<Double>, minRms: Double = MIN_RMS,
        ): Double {
            val rms = rms(samples, start, length)
            if (rms < minRms) return 0.0
            return frequencies.maxOf { toneRms(samples, start, length, it) } / rms
        }

        private fun rms(samples: ShortArray, start: Int, length: Int): Double {
            var energy = 0.0
            for (i in start until start + length) energy += samples[i].toDouble() * samples[i]
            return sqrt(energy / length)
        }

        /** The volume of the note [frequency] alone in the window (Goertzel algorithm). */
        private fun toneRms(samples: ShortArray, start: Int, length: Int, frequency: Double): Double {
            val coefficient = 2 * cos(2 * PI * frequency / SAMPLE_RATE)
            var previous = 0.0
            var beforePrevious = 0.0
            for (i in start until start + length) {
                val current = samples[i] + coefficient * previous - beforePrevious
                beforePrevious = previous
                previous = current
            }
            val power = previous * previous + beforePrevious * beforePrevious - coefficient * previous * beforePrevious
            return sqrt(power.coerceAtLeast(0.0)) * 2 / length / sqrt(2.0)
        }
    }
}
