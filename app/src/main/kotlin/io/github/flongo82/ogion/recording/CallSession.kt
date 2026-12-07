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
 * In both cases it records until there is silence for [END_SILENCE_MS], at most [MAX_MS].
 *
 * It touches neither microphone nor speaker: it receives the audio and tells how it ended.
 */
class CallSession(
    val agent: Agent,
    val path: CallPath,
    private val gate: SpeechGate,
    initialAudio: ShortArray = ShortArray(0),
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
     * Gives the session a chunk of audio. [feedbackBusy] is true while the agent is speaking:
     * the microphone hears the reply, which must be ignored.
     */
    fun accept(samples: ShortArray, count: Int, feedbackBusy: Boolean): Outcome {
        when (state) {
            State.REPLYING -> {
                if (feedbackBusy) return Outcome.Going
                state = State.WAITING
                return accept(samples, count, feedbackBusy)
            }
            State.WAITING -> {
                val speech = gate.accept(samples, count)
                preRoll.append(samples, count)
                preRoll.keepLast(PRE_ROLL_SAMPLES)
                if (speech.count { it } >= ONSET_FRAMES) {
                    state = State.RECORDING
                    val start = preRoll.toArray()
                    record(start, start.size, gate.classify(start))
                    return check()
                }
                waitedSamples += count
                return if (waitedSamples >= WAIT_SPEECH_MS * SAMPLE_RATE / 1000) Outcome.Empty else Outcome.Going
            }
            State.RECORDING -> {
                record(samples, count, gate.accept(samples, count))
                return check()
            }
        }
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
        }
    }

    private fun check(): Outcome {
        val silentMs = silentFrames * SpeechGate.FRAME_MS
        val full = recording.size >= MAX_MS * SAMPLE_RATE / 1000
        if (silentMs < END_SILENCE_MS && !full) return Outcome.Going
        if (speechFrames * SpeechGate.FRAME_MS < MIN_SPEECH_MS) return Outcome.Empty
        val end = if (full) recording.size else minOf(recording.size, speechEnd + TAIL_SAMPLES)
        return Outcome.Recorded(recording.toArray(end))
    }

    companion object {
        /** After the reply, how long to wait for speech to start. */
        const val WAIT_SPEECH_MS = 5_000L
        /** The silence that ends the message. */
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

    /** Keeps only the last [count] samples. */
    fun keepLast(count: Int) {
        if (size <= count) return
        data.copyInto(data, 0, size - count, size)
        size = count
    }

    fun toArray(length: Int = size): ShortArray = data.copyOf(length)
}
