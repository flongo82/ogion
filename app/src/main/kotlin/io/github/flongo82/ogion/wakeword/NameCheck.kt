package io.github.flongo82.ogion.wakeword

import io.github.flongo82.ogion.agents.Agent

/**
 * The checks after the grammar, before calling the agent. The word lab chose them on the real
 * false alarms of 2026-12-07:
 *
 * - **the name must be voice**, for all agents: at night Vosk heard names even in almost silent
 *   audio, too faint to be speech;
 * - **Sazed without a pause** counts only if the full model, without grammar, listening again to
 *   the name hears it as "said", "size" or "zed" ([WakeWords.confirmed]);
 * - **Sazed with a pause** counts if the full model confirms it, or if there was silence before
 *   the name: whoever calls an agent is usually silent first, while the TV false alarms fell in
 *   the middle of speech. From the phone, the full model often hears the "Sazed" said with a
 *   pause as "sei" or "sei zero": on its own it would reject them.
 */
object NameCheck {
    /** How much of the name (in 20 ms frames) must be voice. */
    const val MIN_VOICE_FRACTION = 0.2

    /** The silence before the name that is enough to believe a Sazed with a pause. */
    const val SILENCE_BEFORE_S = 0.5

    /** Vosk starts the name a little late: this much voice attached to the name is still the name. */
    const val ATTACHED_MAX_S = 0.5

    /** A name lasts no longer than this: if Vosk starts it earlier, count from here. */
    const val NAME_MAX_S = 1.5

    private const val FRAME_S = 0.02

    /** What the checks say about a name heard by the grammar. */
    sealed interface Verdict {
        data object Accepted : Verdict
        data object TooWeak : Verdict
        data object NotConfirmed : Verdict
    }

    /**
     * The audio around a name: [voice] tells for each 20 ms frame whether it is voice
     * (see SpeechGate), and the name goes from frame [nameStart] (inclusive) to
     * [nameEnd] (exclusive).
     */
    class Sound(private val voice: BooleanArray, nameStart: Int, private val nameEnd: Int) {
        private val start = maxOf(nameStart, nameEnd - (NAME_MAX_S / FRAME_S).toInt()).coerceIn(0, nameEnd)

        /** How much of the name is voice, from 0 to 1. */
        val voiceFraction: Double
            get() = if (nameEnd <= start) 0.0 else (start until nameEnd).count { voice[it] }.toDouble() / (nameEnd - start)

        /**
         * The seconds of silence just before the name, first going back over the voice attached
         * to the name. If the silence reaches the start of the available audio, all of that
         * counts.
         */
        val silenceBefore: Double
            get() {
                var k = start - 1
                var attached = 0
                while (k >= 0 && attached < ATTACHED_MAX_S / FRAME_S && voice[k]) {
                    attached++
                    k--
                }
                var silent = 0
                while (k >= 0 && !voice[k]) {
                    silent++
                    k--
                }
                return silent * FRAME_S
            }
    }

    /** Does the full model need asking? Not for agents without a second check, nor if the silence is enough. */
    fun needsTranscript(agent: Agent, path: CallPath, sound: Sound): Boolean =
        WakeWords.needsConfirmation(agent) && !(path == CallPath.PAUSE && sound.silenceBefore >= SILENCE_BEFORE_S)

    /** The verdict. [transcript] is the full model's, if [needsTranscript] asked for it. */
    fun verdict(agent: Agent, path: CallPath, sound: Sound, transcript: String?): Verdict = when {
        sound.voiceFraction < MIN_VOICE_FRACTION -> Verdict.TooWeak
        !needsTranscript(agent, path, sound) -> Verdict.Accepted
        transcript != null && WakeWords.confirmed(agent, transcript) -> Verdict.Accepted
        else -> Verdict.NotConfirmed
    }
}
