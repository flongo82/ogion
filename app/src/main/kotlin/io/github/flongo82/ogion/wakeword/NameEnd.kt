package io.github.flongo82.ogion.wakeword

import io.github.flongo82.ogion.listening.SAMPLE_RATE
import io.github.flongo82.ogion.listening.SpeechGate
import kotlin.math.sqrt

/**
 * Where Bartimaeus's name really ends, so that only what comes after it is sent to the agent.
 *
 * When the name is said without a pause Vosk hears "bartimeo" and ends it on the "o": the "-us"
 * (the vowel and then the "s", about 250 ms) stays in the message audio, and Whisper transcribes
 * it ("o s'apri la tapparella"). When it hears "bartimeo s" instead, the end already falls after
 * the "s". The "s" is easy to recognize: it is a hiss, with the signal crossing zero all the time,
 * while vowels cross it only a few times. The message starts where the first "s" around the end of
 * the name according to Vosk ends; if there is none, from the end according to Vosk.
 *
 * Between the name's "s" and that of a command like "spegni" there is usually a short vowel
 * ("Bartimeus-e spegni"), and the first "s" found is the name's. On 2026-12-11, however, Vosk
 * ended the name after the "s" of "spegni": the name's was outside the search, the message started
 * from "-egni" and Canary understood "Prendi". That is why it also looks a bit further back
 * ([EARLY_SEARCH_BEFORE_SAMPLES]), but there only a long "s" counts ([EARLY_HISS_MIN_FRAMES]), and
 * only shortly before the one found ([EARLY_MAX_GAP_FRAMES]): the short bursts of the name's "t"
 * do not count.
 */
object NameEnd {
    /** 10 ms frames: the "s" lasts 100-150 ms, and its end must be seen clearly. */
    const val FRAME_SAMPLES = SAMPLE_RATE / 100
    /** Where to look for the "s": from just before the end of the name per Vosk to just after. */
    const val SEARCH_BEFORE_SAMPLES = SAMPLE_RATE / 4
    const val SEARCH_AFTER_SAMPLES = SAMPLE_RATE * 2 / 5
    /**
     * How far back to look for a long "s" of the name, which Vosk left before the "s" of the next
     * word. On the 78 calls of 2026-12-10 and 2026-12-11 this rule changed only the one where it
     * was needed; the name's "s" lasts 60-160 ms, the bursts of the "t" 30-40.
     */
    const val EARLY_SEARCH_BEFORE_SAMPLES = SAMPLE_RATE * 45 / 100
    private const val EARLY_HISS_MIN_FRAMES = 6
    private const val EARLY_MAX_GAP_FRAMES = 15
    /** Zero crossings per sample: above this it is hiss (the "s" 0.4-0.9, vowels below 0.1). */
    private const val HISS_CROSSINGS = 0.3
    /** The weakest hiss counted as an "s" (out of 32767), and how far above the background noise. */
    private const val HISS_MIN_LEVEL = 60.0
    private const val HISS_OVER_FLOOR = 4.0
    /** Less than 30 ms of hiss is not an "s": it is a burst of noise. */
    private const val HISS_MIN_FRAMES = 3
    /**
     * An "s" longer than this is two "s" joined together: the name's and that of the first
     * word ("Bartimeus, spegni"). Of the second one, the final part is kept.
     */
    private const val DOUBLE_HISS_FRAMES = 22
    private const val KEEP_OF_DOUBLE_FRAMES = 10
    /**
     * How long after the end of the "s" to start the message: the name's "s" fades out and a
     * piece of it remains. On 2026-12-10 Canary transcribed it in front of the command
     * ("Tu spegni", "Se chiudi", "Subassa" for "abbassa"); removing 50-100 ms made it
     * disappear, at 150 ms the "A" of "abbassa" went too. With 60 ms all 30 commands in the
     * tests stayed intact.
     */
    const val AFTER_HISS_SAMPLES = SAMPLE_RATE * 60 / 1000
    /** How much voice after the name means the message is already being said. */
    const val STILL_SPEAKING_MS = 300

    /**
     * The sample of [audio] where the message starts, given that Vosk ends the name at sample
     * [voskEnd] and that the background noise is [floor] (see [SpeechGate.floor]).
     */
    fun messageStart(audio: ShortArray, voskEnd: Int, floor: Double): Int {
        val minLevel = maxOf(HISS_MIN_LEVEL, floor * HISS_OVER_FLOOR)
        val first = maxOf(0, voskEnd - SEARCH_BEFORE_SAMPLES) / FRAME_SAMPLES
        val last = minOf(audio.size / FRAME_SAMPLES, (voskEnd + SEARCH_AFTER_SAMPLES) / FRAME_SAMPLES)
        val found = hisses(audio, first, last, minLevel).firstOrNull { it.last - it.first + 1 >= HISS_MIN_FRAMES }
            ?: return voskEnd.coerceIn(0, audio.size)
        val earlyFirst = maxOf(0, voskEnd - EARLY_SEARCH_BEFORE_SAMPLES) / FRAME_SAMPLES
        val hiss = hisses(audio, earlyFirst, found.first, minLevel).lastOrNull {
            it.last < found.first && it.last - it.first + 1 >= EARLY_HISS_MIN_FRAMES && found.first - (it.last + 1) <= EARLY_MAX_GAP_FRAMES
        } ?: found
        val length = hiss.last - hiss.first + 1
        val end = hiss.last + 1
        return (if (length > DOUBLE_HISS_FRAMES) end - KEEP_OF_DOUBLE_FRAMES else end) * FRAME_SAMPLES
    }

    /** The hiss runs that start between the 10 ms frames [first] and [last] (exclusive), in full. */
    private fun hisses(audio: ShortArray, first: Int, last: Int, minLevel: Double): List<IntRange> {
        val frames = audio.size / FRAME_SAMPLES
        val found = ArrayList<IntRange>()
        var f = first
        while (f < last) {
            if (!isHiss(audio, f, minLevel)) {
                f++
                continue
            }
            var end = f + 1
            while (end < frames && isHiss(audio, end, minLevel)) end++
            found += f until end
            f = end
        }
        return found
    }

    /**
     * True if [voice] (20 ms frames after the name, see [SpeechGate.classify]) has enough voice to
     * say the speaker is already talking: Vosk sometimes closes the phrase on the name even without
     * a pause.
     */
    fun stillSpeaking(voice: BooleanArray): Boolean = voice.count { it } * SpeechGate.FRAME_MS >= STILL_SPEAKING_MS

    private fun isHiss(audio: ShortArray, frame: Int, minLevel: Double): Boolean {
        val start = frame * FRAME_SAMPLES
        var sum = 0.0
        var crossings = 0
        for (i in start until start + FRAME_SAMPLES) {
            val v = audio[i].toDouble()
            sum += v * v
            if (i > start && (audio[i - 1] < 0) != (audio[i] < 0)) crossings++
        }
        return sqrt(sum / FRAME_SAMPLES) >= minLevel && crossings.toDouble() / FRAME_SAMPLES >= HISS_CROSSINGS
    }
}
