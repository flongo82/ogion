package io.github.flongo82.ogion.wakeword

import android.content.res.AssetManager
import io.github.flongo82.ogion.agents.Agent

/** How the agent was called. */
enum class CallPath {
    /** Name and then silence: the agent answers aloud, then you speak. */
    PAUSE,

    /** Name and the message right away: Ogion only makes a sound and records from after the name. */
    CONTINUOUS,
}

/** A word recognized by Vosk, with start and end in seconds from the start of its audio stream. */
data class HeardWord(val text: String, val start: Double, val end: Double)

/** A call: the agent, the path and where the name starts and ends (seconds, as in [HeardWord]). */
data class WakeCall(val agent: Agent, val path: CallPath, val nameStart: Double, val nameEnd: Double)

/**
 * The wake words, as the Italian Vosk model understands them.
 *
 * "Sazed" (sèi-zed) and "Bartimeus" (bar-ti-mè-us) are not in its vocabulary: we rebuild them
 * from words it knows that, read the Italian way, sound like the names. Next to the key phrases
 * the grammar has hundreds of decoy words: without them, Vosk slips the names into the middle of
 * any conversation. The phrases, decoys and rules were chosen by the word lab (dev/word-lab),
 * testing them on the recordings.
 *
 * The grammar alone is not enough: "sei" and "sai" are said all the time, and in a conversation
 * or with the TV on it heard "sei zed" or "said" a few times an hour; on 2026-12-09, in one
 * working day, it also heard five "bartimeo". So after the grammar come the checks of
 * [NameCheck]: the volume of the name, the silence before it and the audio of the name listened
 * to again by the full model, without grammar (see [confirmed]).
 */
object WakeWords {

    /** A key phrase. If [pauseOnly], it counts only before a pause, never when said without one. */
    data class Phrase(val text: String, val agent: Agent, val pauseOnly: Boolean = false) {
        val words: List<String> = text.split(" ")
    }

    /** The key phrases, longest first. */
    val phrases: List<Phrase> = listOf(
        Phrase("sei zed", Agent.SAZED),
        // "said" catches a few more "Sazed", but without a pause it also fires while reading a text aloud.
        Phrase("said", Agent.SAZED, pauseOnly = true),
        Phrase("bartimeo s", Agent.BARTIMAEUS),
        Phrase("bartimeo", Agent.BARTIMAEUS),
    ).sortedByDescending { it.text.length }

    /**
     * If the name is the last word heard but the final result does not arrive for this many
     * seconds after its end, the speaker is still talking: Vosk closes a final result after
     * 0.5-1 s of silence, and in calls with a pause it arrives within 0.9 s of the name.
     */
    const val CONTINUOUS_AFTER_S = 1.3

    /**
     * How Vosk's full model, without grammar, transcribes the real names; when the grammar is
     * wrong instead, it hears the phrase as it was ("sei zero sette", "lo stesso", "sinistra",
     * "divertimento"). For Sazed it hears "said", "size" or "sai zed". For Bartimaeus, in the
     * real calls of 2026-12-08, "bartimeo" and an English tail: "basti news", "balti mans",
     * "dal times", "marti myers". In the lab these words keep the 56 real calls from the phone
     * and the 21 recorded on the computer, and reject the 6 false alarms of 2026-12-08 and
     * 2026-12-09.
     */
    private val confirmations: Map<Agent, Set<String>> = mapOf(
        Agent.SAZED to setOf("said", "size", "zed"),
        Agent.BARTIMAEUS to setOf(
            "bartimeo", "news", "mews", "meu", "us", "mans", "times", "mouse", "tmnews", "martin", "marti", "myers",
        ),
    )

    /**
     * After a silence less is needed: from the phone the full model often hears the "Sazed" said
     * with a pause as "sei" or "sei zero". Silence alone, however, is no longer enough: on
     * 2026-12-09 it let through two random phrases ("città said", "inizio said").
     */
    private val afterSilence: Map<Agent, Set<String>> = mapOf(Agent.SAZED to confirmations.getValue(Agent.SAZED) + "sei")

    /** The audio to listen to again: from a bit before the name starts to a bit after it ends. */
    const val CONFIRM_BEFORE_S = 0.3
    const val CONFIRM_AFTER_S = 0.2

    fun needsConfirmation(agent: Agent): Boolean = agent in confirmations

    /**
     * Does the full model, which heard [transcript], confirm the call? Without a second
     * check, yes. [silenceBefore]: the name was said with a pause, after a silence.
     */
    fun confirmed(agent: Agent, transcript: String, silenceBefore: Boolean = false): Boolean {
        val accepted = (if (silenceBefore) afterSilence[agent] else null) ?: confirmations[agent] ?: return true
        return transcript.split(" ").any { it in accepted }
    }

    /** The decoy word file in the assets: one per line, "#" for comments. */
    private const val DECOYS_ASSET = "wakeword/decoys.txt"

    fun loadDecoys(assets: AssetManager): List<String> =
        assets.open(DECOYS_ASSET).bufferedReader().useLines { lines ->
            lines.map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()
        }

    /**
     * The grammar for Vosk: key phrases, decoy words and "[unk]" for everything else.
     * JSON written by hand in UTF-8: Vosk does not decode \u sequences and would drop
     * the accented words.
     */
    fun grammarJson(decoys: List<String>): String {
        val keys = phrases.map { it.text }.distinct()
        val words = keys + decoys.filter { it !in keys }.distinct() + "[unk]"
        return words.joinToString(",", "[", "]") { "\"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\"" }
    }

    /**
     * Interprets a Vosk result ([final] or partial) that arrived at second [now] of the stream:
     * - a final result that ends with a name is a call with a pause;
     * - a name followed by other words, or left as the last word for more than
     *   [CONTINUOUS_AFTER_S] seconds without a final result, is a call without a pause;
     * - otherwise no call (or not yet).
     */
    fun interpret(words: List<HeardWord>, final: Boolean, now: Double): WakeCall? {
        val tokens = words.map { it.text }
        if (final) {
            phrases.firstOrNull { tokens.endsWith(it.words) }?.let {
                return WakeCall(it.agent, CallPath.PAUSE, words[words.size - it.words.size].start, words.last().end)
            }
        }
        for (phrase in phrases) {
            if (phrase.pauseOnly) continue
            val start = tokens.indexOfSequence(phrase.words)
            if (start < 0) continue
            val last = start + phrase.words.size - 1
            val end = words[last].end
            if (last == tokens.lastIndex && !final && now - end < CONTINUOUS_AFTER_S) return null
            return WakeCall(phrase.agent, CallPath.CONTINUOUS, words[start].start, end)
        }
        return null
    }

    /** The text to show: the recognized words, separated by spaces. */
    fun text(words: List<HeardWord>): String = words.joinToString(" ") { it.text }

    private fun List<String>.endsWith(suffix: List<String>): Boolean =
        size >= suffix.size && takeLast(suffix.size) == suffix

    private fun List<String>.indexOfSequence(sequence: List<String>): Int =
        (0..size - sequence.size).firstOrNull { start -> subList(start, start + sequence.size) == sequence } ?: -1
}
