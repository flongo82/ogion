package io.github.flongo82.ogion.wakeword

import android.content.res.AssetManager
import io.github.flongo82.ogion.agents.Agent

/**
 * The wake words, as the Italian Vosk model understands them.
 *
 * "Sazed" (sèi-zed) and "Bartimeus" (bar-ti-mè-us) are not in its vocabulary: we rebuild them
 * from words it knows that, read the Italian way, sound like the names. Next to the key
 * phrases the grammar has hundreds of decoy words: without them, Vosk slips the names into the
 * middle of any conversation. The phrases and decoys were chosen by the word lab
 * (dev/word-lab), testing them on the recordings.
 *
 * You call with the name alone and wait for the reply: the name counts only if it ends the
 * phrase, that is, if a pause follows. Said without a pause in the middle of a conversation it
 * triggers nothing.
 */
object WakeWords {

    /** Recognized phrase -> called agent. Longer phrases are checked first. */
    val phrases: List<Pair<String, Agent>> = listOf(
        "sei zed" to Agent.SAZED,
        "said" to Agent.SAZED,
        "bartimeo s" to Agent.BARTIMAEUS,
        "bartimeo" to Agent.BARTIMAEUS,
    ).sortedByDescending { it.first.length }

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
        val keys = phrases.map { it.first }.distinct()
        val words = keys + decoys.filter { it !in keys }.distinct() + "[unk]"
        return words.joinToString(",", "[", "]") { "\"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\"" }
    }

    /**
     * The agent called in a finished Vosk phrase: one of the key phrases, as whole words,
     * must be its end. Something else may come before it ("ehi Sazed").
     */
    fun match(text: String): Agent? {
        val tokens = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return phrases.firstOrNull { (phrase, _) ->
            val words = phrase.split(" ")
            tokens.size >= words.size && tokens.takeLast(words.size) == words
        }?.second
    }
}
