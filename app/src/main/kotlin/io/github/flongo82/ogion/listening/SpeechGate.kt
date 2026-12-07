package io.github.flongo82.ogion.listening

import kotlin.math.sqrt

/**
 * Tells whether someone is speaking from the volume of the audio, in 20 ms frames: voice is what
 * exceeds the background noise by a good margin. The background noise is the minimum of the volume,
 * measured in 60 ms blocks, over the last 3 seconds: even when speaking continuously, between one
 * word and the next the volume falls back almost to that level. So it adapts by itself to more or
 * less quiet rooms, and a constant noise (a fan starting) is no longer voice after a few seconds.
 */
class SpeechGate(
    /** How many times the background noise a frame must exceed to be voice. */
    private val ratio: Double = 2.5,
    /** Below this volume (out of 32767) it is never voice, even in a very quiet room. */
    private val minLevel: Double = 150.0,
) {
    private val blockLevels = ArrayDeque<Double>()
    private var blockSum = 0.0
    private var blockFrames = 0

    /** The estimated background noise (average volume of a frame, out of 32767). */
    var floor = minLevel / ratio
        private set

    /** The volume of the last frame, for tests. */
    var lastLevel = 0.0
        private set

    /**
     * Examines [count] samples and tells, for each 20 ms frame, whether it is voice.
     * Samples beyond the last whole frame are ignored: listening chunks are
     * always multiples of 20 ms.
     */
    fun accept(samples: ShortArray, count: Int): BooleanArray {
        val frames = count / FRAME_SAMPLES
        return BooleanArray(frames) { f ->
            val level = level(samples, f * FRAME_SAMPLES)
            lastLevel = level
            track(level)
            level > maxOf(floor * ratio, minLevel)
        }
    }

    /** Like [accept], but without updating the background noise: for audio already examined once. */
    fun classify(samples: ShortArray, from: Int = 0, count: Int = samples.size - from): BooleanArray =
        BooleanArray(count / FRAME_SAMPLES) { f -> level(samples, from + f * FRAME_SAMPLES) > maxOf(floor * ratio, minLevel) }

    private fun level(samples: ShortArray, start: Int): Double {
        var sum = 0.0
        for (i in start until start + FRAME_SAMPLES) sum += samples[i].toDouble() * samples[i]
        return sqrt(sum / FRAME_SAMPLES)
    }

    private fun track(level: Double) {
        blockSum += level
        blockFrames++
        if (blockFrames < FRAMES_PER_BLOCK) return
        blockLevels.addLast(blockSum / blockFrames)
        if (blockLevels.size > HISTORY_BLOCKS) blockLevels.removeFirst()
        blockSum = 0.0
        blockFrames = 0
        floor = blockLevels.min()
    }

    companion object {
        const val FRAME_SAMPLES = SAMPLE_RATE / 50
        const val FRAME_MS = 20
        private const val FRAMES_PER_BLOCK = 3
        /** The last 3 seconds. */
        private const val HISTORY_BLOCKS = 50
    }
}
