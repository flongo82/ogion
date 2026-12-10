package io.github.flongo82.ogion.listening

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Recognizes one of Ogion's chimes in the microphone: a window in which one of its frequencies
 * makes up almost all of the volume. Voice never does: even in vowels the volume is split among
 * many harmonics.
 *
 * Needed because the clock alone is not enough: on 2026-12-10 the reopen chime reached the
 * microphone 130-230 ms after it started (the Samsung speaker turns on late for short sounds),
 * and ended up in the audio sent to Home Assistant.
 */
object ChimeEcho {
    /** 50 ms windows: a 60-90 ms note fills at least one. */
    const val WINDOW = SAMPLE_RATE / 20

    /** Below this volume it does not count: it is the room's background or the tail of the note. */
    const val MIN_RMS = 200.0

    /**
     * How much of the volume must come from a single note, from 0 to 1. On the 2026-12-10
     * recordings the notes were between 0.8 and 1, the voice windows below 0.7.
     */
    const val MIN_SHARE = 0.75

    /** True if one of the [frequencies] is heard in one of the [WINDOW] windows of [samples]. */
    fun heard(samples: ShortArray, count: Int, frequencies: Collection<Double>): Boolean {
        if (frequencies.isEmpty()) return false
        var start = 0
        while (start + WINDOW <= count) {
            if (share(samples, start, WINDOW, frequencies) >= MIN_SHARE) return true
            start += WINDOW
        }
        return false
    }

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
