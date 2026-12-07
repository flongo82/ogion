package io.github.flongo82.ogion.wakeword

import io.github.flongo82.ogion.agents.Agent
import io.github.flongo82.ogion.listening.SAMPLE_RATE
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File

/** A called agent, with the text in which Vosk recognized the name. */
data class Detection(val agent: Agent, val heard: String)

/**
 * Recognizes the wake words with Vosk, limited to the grammar of [WakeWords] (key phrases
 * plus decoy words). It only looks at final results: Vosk closes a phrase after 0.5-1 s of
 * silence, and the name must be its end. So it answers when you stop after the name, and not
 * when the name comes up in the middle of a conversation.
 */
class VoskDetector(modelDir: File, decoys: List<String>) : AutoCloseable {
    private val model: Model
    private val recognizer: Recognizer

    /** The last text Vosk heard (almost always "[unk]"), for the test screen. */
    var lastHeard: String = ""
        private set

    init {
        LibVosk.setLogLevel(LogLevel.WARNINGS)
        model = Model(modelDir.absolutePath)
        recognizer = Recognizer(model, SAMPLE_RATE.toFloat(), WakeWords.grammarJson(decoys))
    }

    /** Analyzes a chunk of audio. If a phrase that just ended calls an agent, returns it. */
    fun accept(samples: ShortArray, count: Int): Detection? {
        if (!recognizer.acceptWaveForm(samples, count)) {
            // Phrase still in progress: the partial result is only for the test screen.
            JSONObject(recognizer.partialResult).optString("partial").takeIf { it.isNotEmpty() }?.let { lastHeard = it }
            return null
        }
        val text = JSONObject(recognizer.result).optString("text")
        if (text.isNotEmpty()) lastHeard = text
        val agent = WakeWords.match(text) ?: return null
        return Detection(agent, text)
    }

    /** Forgets the audio already heard, for example an agent's reply. */
    fun reset() {
        recognizer.reset()
    }

    override fun close() {
        recognizer.close()
        model.close()
    }
}
