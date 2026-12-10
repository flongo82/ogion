package io.github.flongo82.ogion.recording

import io.github.flongo82.ogion.agents.Agent
import io.github.flongo82.ogion.listening.SAMPLE_RATE
import io.github.flongo82.ogion.listening.SpeechGate
import io.github.flongo82.ogion.wakeword.CallPath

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
 * chimes never go to the agent ([dropEarly]).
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

    init {
        if (state == State.RECORDING && initialAudio.isNotEmpty()) {
            record(initialAudio, initialAudio.size, gate.classify(initialAudio))
        }
    }

    /**
     * Gives the session a chunk of audio. [feedbackBusy] is true while the agent is speaking or
     * Ogion is playing a sound: the microphone hears them, and that audio must be ignored until
     * recording starts.
     */
    fun accept(samples: ShortArray, count: Int, feedbackBusy: Boolean): Outcome {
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
                return accept(samples, count, feedbackBusy)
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

    /**
     * Forgets the audio kept aside while waiting for speech to start: it is called while an
     * Ogion chime is playing. On 2026-12-10 the mic reopen chime reached Home Assistant in
     * front of each "sì" and "no". Once recording has started it does nothing.
     */
    fun dropEarly() {
        if (state != State.RECORDING) preRoll.clear()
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
        if (state != State.RECORDING || speechFrames * SpeechGate.FRAME_MS < MIN_SPEECH_MS) return Outcome.Empty
        return Outcome.Recorded(recording.toArray(minOf(recording.size, speechEnd + TAIL_SAMPLES)))
    }

    private fun record(samples: ShortArray, count: Int, speech: BooleanArray) {
        val start = recording.size
        recording.append(samples, count)
        onAudio?.invoke(samples, count)
        speech.forEachIndexed { f, isSpeech ->
            if (isSpeech) {
                speechFrames++
                silentFrames = 0
                speechEnd = start + (f + 1) * SpeechGate.FRAME_SAMPLES
            } else {
                silentFrames++
            }
        }
    }

    private fun check(): Outcome {
        val silentMs = silentFrames * SpeechGate.FRAME_MS
        val full = recording.size >= maxMs * SAMPLE_RATE / 1000
        if (silentMs < endSilenceMs && !full) return Outcome.Going
        if (speechFrames * SpeechGate.FRAME_MS < MIN_SPEECH_MS) return Outcome.Empty
        val end = if (full) recording.size else minOf(recording.size, speechEnd + TAIL_SAMPLES)
        return Outcome.Recorded(recording.toArray(end))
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
