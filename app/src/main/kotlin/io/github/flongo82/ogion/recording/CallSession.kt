package io.github.flongo82.ogion.recording

import io.github.flongo82.ogion.agents.Agent
import io.github.flongo82.ogion.listening.SAMPLE_RATE
import io.github.flongo82.ogion.listening.SpeechGate
import io.github.flongo82.ogion.wakeword.CallPath
import kotlin.math.sqrt

/**
 * What happens after a call, chunk of audio after chunk of audio, up to the voice note:
 * - with a pause the agent replies; once the reply is over Ogion waits for speech to start
 *   and, if nothing is said for [WAIT_SPEECH_MS], gives up;
 * - without a pause the recording starts right after the name ([initialAudio], kept aside by
 *   listening while Ogion was working out that it had been called).
 * In both cases it records until there is silence for [endSilenceMs], at most [maxMs].
 * With [onAudio] every recorded chunk also goes elsewhere right away, for example to an agent
 * that listens while one speaks; if it is the agent that notices the phrase has ended,
 * [finish] closes earlier.
 * With [earlyStartMs] it also keeps the audio of the last moments when the agent still
 * counted as busy (the wait for the echo after its voice): whoever starts speaking as soon as
 * the agent falls silent does not lose the first word. If one starts later, 300 ms in front
 * of the voice are enough: a recognizer that receives less silence replies sooner. Ogion's
 * chimes never go to the agent (see [accept]).
 *
 * With [holdWeak], while waiting for speech to start, [onAudio] receives the audio only when
 * it is clear that it is voice: [HOLD_SPEECH_MS] of voice or a frame at least [HOLD_LEVEL]
 * loud. Until then it holds it back; if the phrase ends first, it forgets it ([onWeak]) and
 * keeps waiting. On 2026-12-10 a weak sound with the mic reopened reached Home Assistant,
 * Canary turned it into "Grazie." and the pending confirmation was dropped.
 *
 * With [leadBeforeChime], if after a chime cut the voice is already loud, the last 50 ms
 * dropped also come back in front of the voice (see [accept]).
 *
 * It touches neither microphone nor speaker: it receives the audio and tells how it ended.
 */
class CallSession(
    val agent: Agent,
    val path: CallPath,
    private val gate: SpeechGate,
    initialAudio: ShortArray = ShortArray(0),
    private val waitSpeechMs: Long = WAIT_SPEECH_MS,
    private val maxMs: Int = MAX_MS,
    private val onAudio: ((ShortArray, Int) -> Unit)? = null,
    private val endSilenceMs: Int = END_SILENCE_MS,
    private val earlyStartMs: Int = 0,
    private val holdWeak: Boolean = false,
    private val onWeak: ((speechMs: Int, peak: Int) -> Unit)? = null,
    private val leadBeforeChime: Boolean = false,
) {
    sealed interface Outcome {
        /** Still going. */
        data object Going : Outcome

        /** The message, 16 kHz audio, from the first to the last word (with a little margin). */
        class Recorded(val pcm: ShortArray) : Outcome

        /** Nothing to record: nobody spoke after the reply, or there was no voice. */
        data object Empty : Outcome
    }

    private enum class State { REPLYING, WAITING, RECORDING }

    private var state = if (path == CallPath.PAUSE) State.REPLYING else State.RECORDING
    private val recording = PcmBuffer()
    private val preRoll = PcmBuffer()
    private val earlySamples = SAMPLE_RATE * earlyStartMs / 1000
    private val preRollSamples = PRE_ROLL_SAMPLES + earlySamples
    private var waitedSamples = 0L
    private var silentFrames = 0
    private var speechFrames = 0
    private var speechEnd = 0
    /** True while the recorded audio is held back (see [holdWeak]). */
    private var held = holdWeak && state != State.RECORDING
    /** The loudest 20 ms frame of the held-back audio. */
    private var loudest = 0.0
    /** The last [LEAD_SAMPLES] dropped for a chime: back in front of the voice if it starts loud after the cut. */
    private val beforeCut = PcmBuffer()
    /** The audio after the chime cut, until there is enough to tell whether it starts loud. */
    private val afterCut = PcmBuffer()
    private var cutPending = false

    init {
        if (state == State.RECORDING && initialAudio.isNotEmpty()) {
            record(initialAudio, initialAudio.size, gate.classify(initialAudio))
        }
    }

    /**
     * Gives the session a chunk of audio. [feedbackBusy] is true while the agent is speaking or
     * Ogion is playing a sound: the microphone hears them, and that audio must be ignored until
     * recording starts.
     * [chimeEnd] tells how far into the chunk an Ogion chime can be heard: if recording has not
     * started yet, everything up to there is dropped, together with the audio kept aside, and the
     * rest is kept. On 2026-12-10 the reopen chime reached Home Assistant in front of each "sì" and
     * "no"; then, by dropping whole chunks, the start of a "sì" said right after it vanished.
     * [samples] already arrives without the chimes where there is voice over them (see ChimeEcho):
     * if one starts speaking while they play, the cut ends there.
     *
     * With [leadBeforeChime], if the voice is already loud after the cut ([LOUD_START_LEVEL]), the
     * last [LEAD_SAMPLES] dropped also come back in front, they too without the chime: on
     * 2026-12-11 the "s" of a "sì" said softly over the end of the chime stayed before the cut and
     * Home Assistant understood "Grazie.".
     */
    fun accept(samples: ShortArray, count: Int, feedbackBusy: Boolean, chimeEnd: Int = 0): Outcome {
        if (state != State.RECORDING) {
            if (chimeEnd > 0) {
                preRoll.clear()
                if (leadBeforeChime) {
                    // What was waiting after an earlier cut comes before this one: it is dropped too.
                    val waiting = afterCut.toArray()
                    afterCut.clear()
                    beforeCut.append(waiting, waiting.size)
                    beforeCut.append(samples, minOf(chimeEnd, count))
                    beforeCut.keepLast(LEAD_SAMPLES)
                    cutPending = true
                }
                if (chimeEnd >= count) return Outcome.Going
                return accept(samples.copyOfRange(chimeEnd, count), count - chimeEnd, feedbackBusy)
            }
            if (cutPending) {
                afterCut.append(samples, count)
                if (afterCut.size < SpeechGate.FRAME_SAMPLES) return Outcome.Going
                cutPending = false
                val after = afterCut.toArray()
                afterCut.clear()
                val audio = if (level(after, 0) >= LOUD_START_LEVEL) beforeCut.toArray() + after else after
                beforeCut.clear()
                return take(audio, audio.size, feedbackBusy)
            }
        }
        return take(samples, count, feedbackBusy)
    }

    private fun take(samples: ShortArray, count: Int, feedbackBusy: Boolean): Outcome {
        when (state) {
            State.REPLYING -> {
                if (feedbackBusy) {
                    if (earlySamples > 0) {
                        preRoll.append(samples, count)
                        preRoll.keepLast(earlySamples)
                    }
                    return Outcome.Going
                }
                state = State.WAITING
                return take(samples, count, feedbackBusy)
            }
            State.WAITING -> {
                // A sound of Ogion's that reached the microphone late: it is not voice, and starts nothing.
                if (feedbackBusy) {
                    preRoll.append(samples, count)
                    preRoll.keepLast(preRollSamples + count)
                    return Outcome.Going
                }
                val speech = gate.accept(samples, count)
                preRoll.append(samples, count)
                // The echo-wait audio only matters if one speaks at once; later, 300 ms before the chunk suffice.
                preRoll.keepLast((if (waitedSamples < earlySamples) preRollSamples else PRE_ROLL_SAMPLES) + count)
                if (speech.count { it } >= ONSET_FRAMES) {
                    state = State.RECORDING
                    val start = preRoll.toArray()
                    record(start, start.size, gate.classify(start))
                    return check()
                }
                waitedSamples += count
                return if (waitedSamples >= waitSpeechMs * SAMPLE_RATE / 1000) Outcome.Empty else Outcome.Going
            }
            State.RECORDING -> {
                record(samples, count, gate.accept(samples, count))
                return check()
            }
        }
    }

    /** True if, since the recording started, at least a little voice has been heard. */
    val heardSpeech: Boolean get() = speechFrames > 0

    /** How much voice has been heard since the recording started, in ms. */
    val speechMs: Int get() = speechFrames * SpeechGate.FRAME_MS

    /** All the audio recorded so far (the same passed to [onAudio]), without cuts. */
    fun recorded(): ShortArray = recording.toArray()

    /** How long it has been silent, in ms, after the last voice frame: tells when the phrase has ended. */
    val trailingSilenceMs: Int get() = silentFrames * SpeechGate.FRAME_MS

    /** Closes right away: how it ended with the audio received so far. */
    fun finish(): Outcome {
        if (state != State.RECORDING || held || speechFrames * SpeechGate.FRAME_MS < MIN_SPEECH_MS) return Outcome.Empty
        return Outcome.Recorded(recording.toArray(minOf(recording.size, speechEnd + TAIL_SAMPLES)))
    }

    private fun record(samples: ShortArray, count: Int, speech: BooleanArray) {
        val start = recording.size
        recording.append(samples, count)
        speech.forEachIndexed { f, isSpeech ->
            if (isSpeech) {
                speechFrames++
                silentFrames = 0
                speechEnd = start + (f + 1) * SpeechGate.FRAME_SAMPLES
            } else {
                silentFrames++
            }
            if (held) loudest = maxOf(loudest, level(samples, f * SpeechGate.FRAME_SAMPLES))
        }
        when {
            !held -> onAudio?.invoke(samples, count)
            speechFrames * SpeechGate.FRAME_MS >= HOLD_SPEECH_MS || loudest >= HOLD_LEVEL -> {
                held = false
                val all = recording.toArray()
                onAudio?.invoke(all, all.size)
            }
        }
    }

    private fun check(): Outcome {
        val silentMs = silentFrames * SpeechGate.FRAME_MS
        val full = recording.size >= maxMs * SAMPLE_RATE / 1000
        if (silentMs < endSilenceMs && !full) return Outcome.Going
        if (held) return forgetWeak()
        if (speechFrames * SpeechGate.FRAME_MS < MIN_SPEECH_MS) return Outcome.Empty
        val end = if (full) recording.size else minOf(recording.size, speechEnd + TAIL_SAMPLES)
        return Outcome.Recorded(recording.toArray(end))
    }

    /** A held-back sound ended without becoming clear voice: it is forgotten and waiting goes on. */
    private fun forgetWeak(): Outcome {
        onWeak?.invoke(speechFrames * SpeechGate.FRAME_MS, loudest.toInt())
        waitedSamples += recording.size
        recording.clear()
        preRoll.clear()
        speechFrames = 0
        silentFrames = 0
        speechEnd = 0
        loudest = 0.0
        state = State.WAITING
        return if (waitedSamples >= waitSpeechMs * SAMPLE_RATE / 1000) Outcome.Empty else Outcome.Going
    }

    private fun level(samples: ShortArray, start: Int): Double {
        var sum = 0.0
        for (i in start until minOf(start + SpeechGate.FRAME_SAMPLES, samples.size)) sum += samples[i].toDouble() * samples[i]
        return sqrt(sum / SpeechGate.FRAME_SAMPLES)
    }

    companion object {
        /** After the reply, how long to wait for speech to start. */
        const val WAIT_SPEECH_MS = 5_000L
        /** The silence that ends the message (for a voice note: one can pause to think). */
        const val END_SILENCE_MS = 2_000
        /** The longest message. */
        const val MAX_MS = 120_000
        /** Less voice than this is not a message. */
        const val MIN_SPEECH_MS = 300
        /**
         * When the held-back audio is surely voice (see holdWeak): plenty of voice, or a loud
         * enough 20 ms frame. On 2026-12-10 the sound that became "Grazie." had 140 ms of voice
         * and peak 326; the weakest real reply ("no") peak 363 but 280 ms of voice. On
         * 2026-12-11 a dull thud after "Dimmi." (80 ms, peak 480) became "Grazie."; the shortest
         * real reply, a "Sì." with 120 ms of voice, had peak 1013.
         */
        const val HOLD_SPEECH_MS = 200
        const val HOLD_LEVEL = 700.0
        /**
         * How loud the first 20 ms frame after a chime cut must be for the voice to have already
         * started over the chime. After the chime its tail lingers in the room, around 100; on
         * 2026-12-11 the "sì" that had lost its "s" started at 650.
         */
        const val LOUD_START_LEVEL = 400.0
        /** How much audio dropped for a chime comes back in front of a voice that starts loud. */
        const val LEAD_SAMPLES = SAMPLE_RATE * 50 / 1000
        /** Voice frames, in a 100 ms chunk, for speech to count as started. */
        private const val ONSET_FRAMES = 2
        /** Audio kept before the start of speech and after its end. */
        private const val PRE_ROLL_SAMPLES = SAMPLE_RATE * 3 / 10
        private const val TAIL_SAMPLES = SAMPLE_RATE * 3 / 10
    }
}

/** Audio that grows chunk by chunk, without copying it again at every chunk. */
class PcmBuffer {
    private var data = ShortArray(SAMPLE_RATE)
    var size = 0
        private set

    fun append(samples: ShortArray, count: Int) {
        if (size + count > data.size) data = data.copyOf(maxOf(data.size * 2, size + count))
        samples.copyInto(data, size, 0, count)
        size += count
    }

    fun clear() {
        size = 0
    }

    /** Keeps only the last [count] samples. */
    fun keepLast(count: Int) {
        if (size <= count) return
        data.copyInto(data, 0, size - count, size)
        size = count
    }

    fun toArray(length: Int = size): ShortArray = data.copyOf(length)
}
