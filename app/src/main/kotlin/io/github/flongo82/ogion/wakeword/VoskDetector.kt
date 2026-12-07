package io.github.flongo82.ogion.wakeword

import io.github.flongo82.ogion.agents.Agent
import io.github.flongo82.ogion.listening.SAMPLE_RATE
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File

/**
 * A called agent: the path, the text in which Vosk recognized the name and the sample of
 * the audio (counted from when listening started) at which the name ends.
 */
data class Detection(val agent: Agent, val path: CallPath, val heard: String, val nameEndSample: Long)

/**
 * Recognizes the wake words with Vosk, limited to the grammar of [WakeWords] (key phrases plus
 * decoy words), and works out whether the speaker stopped after the name or keeps talking (see
 * [WakeWords.interpret]).
 *
 * All the listening audio passes through here: with [accept] it goes to Vosk, with [skip]
 * (while an agent replies or a recording is under way) it does not. So the detector knows which
 * point of listening each word corresponds to: Vosk's times count only the audio it has
 * received.
 */
class VoskDetector(modelDir: File, decoys: List<String>) : AutoCloseable {
    private val model: Model
    private val recognizer: Recognizer

    /** Samples passed to Vosk, and listening samples not passed to Vosk. */
    private var fed = 0L
    private var skipped = 0L
    private var paused = false

    /** The last text Vosk heard, for the test screen. */
    var lastHeard: String = ""
        private set

    /** How many phrases Vosk has closed, and the last non-empty one: for the test log. */
    var finals = 0
        private set
    var lastFinal: String = ""
        private set

    init {
        LibVosk.setLogLevel(LogLevel.WARNINGS)
        model = Model(modelDir.absolutePath)
        recognizer = Recognizer(model, SAMPLE_RATE.toFloat(), WakeWords.grammarJson(decoys)).apply {
            setWords(true)
            setPartialWords(true)
        }
    }

    /** Analyzes a chunk of audio. If it hears a call it returns it and starts over. */
    fun accept(samples: ShortArray, count: Int): Detection? {
        if (paused) {
            // After a pause Vosk must forget the interrupted phrase. Its clock carries on from
            // where it left off: the skipped samples are added back by [skipped].
            recognizer.reset()
            paused = false
        }
        val final = recognizer.acceptWaveForm(samples, count)
        fed += count
        val json = JSONObject(if (final) recognizer.result else recognizer.partialResult)
        val list = json.optJSONArray(if (final) "result" else "partial_result")
        val words = (0 until (list?.length() ?: 0)).map { i ->
            val word = list!!.getJSONObject(i)
            HeardWord(word.getString("word"), word.getDouble("end"))
        }
        if (words.isNotEmpty()) lastHeard = WakeWords.text(words)
        if (final) {
            finals++
            if (words.isNotEmpty()) lastFinal = WakeWords.text(words)
        }

        val call = WakeWords.interpret(words, final, fed.toDouble() / SAMPLE_RATE) ?: return null
        recognizer.reset()
        val nameEnd = (call.nameEnd * SAMPLE_RATE).toLong() + skipped
        return Detection(call.agent, call.path, WakeWords.text(words), nameEnd)
    }

    /** Lets a chunk of audio go by without giving it to Vosk. */
    fun skip(count: Int) {
        skipped += count
        paused = true
    }

    override fun close() {
        recognizer.close()
        model.close()
    }
}
