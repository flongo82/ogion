package io.github.flongo82.ogion.listening

/**
 * When to make Vosk work: only while someone is speaking. Vosk is the part of listening that
 * uses the most: on 2026-12-08, with the screen off, it worked a quarter of the time and Ogion
 * used more than half of the battery used by the phone. [SpeechGate] instead costs almost
 * nothing. So:
 * - at the first stretch of voice Vosk wakes up and replays from the audio buffer the chunk just
 *   before ([preRollSamples]), because the start of the name might have been too weak to count
 *   as voice;
 * - after [hangoverSamples] without voice it goes back to sleep and closes the phrase in progress,
 *   which might end with the name (see [io.github.flongo82.ogion.wakeword.VoskDetector.flush]).
 *
 * A name without voice would not pass the checks of
 * [io.github.flongo82.ogion.wakeword.NameCheck] anyway. In the word lab, with 1 second of
 * replay and 2 of waiting, Vosk recognizes the same calls as when it is always awake, and adds no
 * false alarms; with 1 second of waiting it misses a few.
 */
class Doze(
    private val preRollSamples: Int = PRE_ROLL_SAMPLES,
    private val hangoverSamples: Int = HANGOVER_SAMPLES,
) {
    /** What to do with an audio chunk. */
    sealed interface Step {
        /** Give it to Vosk. */
        data object Listen : Step

        /** Wake Vosk: first give it the last [preRoll] samples skipped, then this chunk. */
        data class Wake(val preRoll: Int) : Step

        /** Put Vosk back to sleep: close the phrase in progress and skip this chunk. */
        data object Sleep : Step

        /** Vosk is asleep: skip this chunk. */
        data object Skip : Step
    }

    /** True if Vosk is listening. At startup it is awake, and it falls asleep at the first silence. */
    var awake = true
        private set
    private var quiet = 0L
    private var asleepFor = 0L

    /** Decides for a chunk of [count] samples; [voice] is true if [SpeechGate] heard voice in it. */
    fun next(voice: Boolean, count: Int): Step {
        if (voice) {
            quiet = 0
            if (awake) return Step.Listen
            awake = true
            return Step.Wake(minOf(preRollSamples.toLong(), asleepFor).toInt())
        }
        if (!awake) {
            asleepFor += count
            return Step.Skip
        }
        quiet += count
        if (quiet < hangoverSamples) return Step.Listen
        awake = false
        asleepFor = count.toLong()
        return Step.Sleep
    }

    companion object {
        /** How much audio to replay when Vosk wakes up. */
        const val PRE_ROLL_SAMPLES = SAMPLE_RATE
        /** How much silence before Vosk goes back to sleep: more than the time it needs to close a phrase. */
        const val HANGOVER_SAMPLES = SAMPLE_RATE * 2
    }
}
