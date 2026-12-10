package io.github.flongo82.ogion.listening

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Follows Ogion's last sound in the microphone and tells, audio chunk after audio chunk, how far it
 * reaches: what comes before goes to no agent, what comes after does, even if it is in the same
 * chunk.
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
 * the sound plus [TAIL_MS] from its start: a vowel that resembles it does not eat the voice.
 */
class ChimeEcho {
    private var frequencies: List<Double> = emptyList()
    private var maxSamples = 0
    /** For how many more samples to look for the sound that is about to start. */
    private var listenLeft = 0
    /** Where the note started, relative to the current chunk (negative if earlier), if it is still heard. */
    private var onset: Int? = null
    /** Where the first note of the sound was heard, likewise: the maximum length counts from there. */
    private var first: Int? = null

    /** A sound just started: its notes, how long it lasts and how soon it begins. */
    fun expect(frequencies: Collection<Double>, lengthMs: Int, delayMs: Int = 0) {
        this.frequencies = frequencies.filter { it > 0 }.distinct()
        maxSamples = (lengthMs + TAIL_MS) * SAMPLE_RATE / 1000
        listenLeft = (delayMs + lengthMs + LISTEN_MS) * SAMPLE_RATE / 1000
        onset = null
        first = null
    }

    /**
     * How far the sound reaches in [samples], 0 if it is not heard. It is searched in [WINDOW]
     * windows that overlap ([HOP]); in the last one in which the note is heard, the end is the last
     * quarter in which it is still heard alone: after it there may be voice, and that must be kept.
     */
    fun end(samples: ShortArray, count: Int): Int {
        if (frequencies.isEmpty() || (listenLeft <= 0 && onset == null)) return 0
        var last = -1
        var start = 0
        while (start + WINDOW <= count) {
            val share = share(samples, start, WINDOW, frequencies)
            val inTime = first.let { it == null || start + WINDOW - HOP - it <= maxSamples }
            if (onset == null) {
                if (share >= MIN_SHARE && inTime) {
                    onset = start
                    if (first == null) first = start
                    last = start
                }
            } else if (share >= TAIL_SHARE && inTime) {
                last = start
            } else {
                onset = null
            }
            start += HOP
        }
        onset = onset?.let { it - count }
        first = first?.let { it - count }
        listenLeft -= count
        if (last < 0) return 0
        val quarter = (WINDOW / HOP - 1 downTo 0).firstOrNull { q ->
            share(samples, last + q * HOP, HOP, frequencies) >= TAIL_SHARE
        } ?: (WINDOW / HOP / 2 - 1)
        return last + (quarter + 1) * HOP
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

        /** How much of the window's volume comes from the loudest note of [frequencies], 0 to 1; 0 if too quiet. */
        internal fun share(samples: ShortArray, start: Int, length: Int, frequencies: Collection<Double>): Double {
            var energy = 0.0
            for (i in start until start + length) energy += samples[i].toDouble() * samples[i]
            val rms = sqrt(energy / length)
            if (rms < MIN_RMS) return 0.0
            return frequencies.maxOf { toneRms(samples, start, length, it) } / rms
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
