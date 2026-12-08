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
 * A called agent: the path, the text in which Vosk recognized the name and the samples of
 * the audio (counted from when listening started) at which the name starts and ends.
 */
data class Detection(
    val agent: Agent,
    val path: CallPath,
    val heard: String,
    val nameStartSample: Long,
    val nameEndSample: Long,
)

/**
 * Recognizes the wake words with Vosk, limited to the grammar of [WakeWords] (key phrases plus
 * decoy words), and works out whether the speaker stopped after the name or keeps talking (see
 * [WakeWords.interpret]).
 *
 * All the listening audio passes through here: with [accept] it goes to Vosk, with [skip]
 * (while an agent replies, a recording is under way or nobody is speaking) it does not. So the
 * detector knows which point of listening each word corresponds to: Vosk's times count only the
 * audio it has received. When Vosk goes back to sleep [flush] closes the phrase in progress;
 * when it wakes up, [rewind] makes it listen again to some of the skipped audio (see
 * [io.github.flongo82.ogion.listening.Doze]).
 *
 * With [transcribe] it also does the second check: it transcribes a piece of audio with the
 * full model, without grammar (see [WakeWords.confirmed]).
 */
class VoskDetector(modelDir: File, decoys: List<String>) : AutoCloseable {
    private val model: Model
    private val recognizer: Recognizer
    /** The same model without grammar: it transcribes any word, but only for the second check. */
    private val transcriber: Recognizer

    /** Samples passed to Vosk, and listening samples not passed to Vosk. */
    private var fed = 0L
    private var skipped = 0L
    /** Samples skipped in a row since the last chunk given to Vosk: the ones [rewind] can take back. */
    private var skippedRun = 0L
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
        transcriber = Recognizer(model, SAMPLE_RATE.toFloat())
    }

    /**
     * Runs the full model once on one second of noise: the first transcription is much slower
     * than the others, and it is better to pay for it at startup than at the first call.
     * Returns how long it took, in milliseconds.
     */
    fun warmUp(): Long {
        val started = System.nanoTime()
        val random = java.util.Random(0)
        transcribe(ShortArray(SAMPLE_RATE) { (random.nextGaussian() * 30).toInt().toShort() })
        return (System.nanoTime() - started) / 1_000_000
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
        skippedRun = 0
        return heard(if (final) recognizer.result else recognizer.partialResult, final)
    }

    /**
     * Closes the phrase Vosk was listening to, as if silence followed, and tells whether it ended
     * with a call. To be used when Vosk stops receiving audio because nobody is speaking.
     * Afterwards Vosk starts over on its own (since version 0.3.45 it recreates everything at the
     * next chunk).
     */
    fun flush(): Detection? {
        if (paused) return null
        paused = true
        return heard(recognizer.finalResult, final = true)
    }

    /**
     * Takes back the last [count] skipped samples, to give them to Vosk again together with the
     * next chunk; at most those skipped since the last chunk it received. Returns how many.
     */
    fun rewind(count: Int): Int {
        val back = minOf(count.toLong(), skippedRun).toInt()
        skipped -= back
        skippedRun -= back
        return back
    }

    /** Reads a Vosk result: if there is a call it returns it and starts over. */
    private fun heard(result: String, final: Boolean): Detection? {
        val json = JSONObject(result)
        val list = json.optJSONArray(if (final) "result" else "partial_result")
        val words = (0 until (list?.length() ?: 0)).map { i ->
            val word = list!!.getJSONObject(i)
            HeardWord(word.getString("word"), word.getDouble("start"), word.getDouble("end"))
        }
        if (words.isNotEmpty()) lastHeard = WakeWords.text(words)
        if (final) {
            finals++
            if (words.isNotEmpty()) lastFinal = WakeWords.text(words)
        }

        val call = WakeWords.interpret(words, final, fed.toDouble() / SAMPLE_RATE) ?: return null
        recognizer.reset()
        val nameStart = (call.nameStart * SAMPLE_RATE).toLong() + skipped
        val nameEnd = (call.nameEnd * SAMPLE_RATE).toLong() + skipped
        return Detection(call.agent, call.path, WakeWords.text(words), nameStart, nameEnd)
    }

    /** Transcribes [samples] with the full model, without grammar: the words separated by spaces. */
    fun transcribe(samples: ShortArray): String {
        transcriber.reset()
        transcriber.acceptWaveForm(samples, samples.size)
        return JSONObject(transcriber.finalResult).optString("text")
    }

    /** Lets a chunk of audio go by without giving it to Vosk. */
    fun skip(count: Int) {
        skipped += count
        skippedRun += count
        paused = true
    }

    override fun close() {
        transcriber.close()
        recognizer.close()
        model.close()
    }
}
