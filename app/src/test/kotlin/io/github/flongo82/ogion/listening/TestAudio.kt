package io.github.flongo82.ogion.listening

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** Fake audio for the tests, and the word lab recordings if they are there. */
object TestAudio {
    private val random = Random(42)

    /** Light background noise, around [level] out of 32767. */
    fun noise(ms: Int, level: Int = 60): ShortArray =
        ShortArray(SAMPLE_RATE * ms / 1000) { (random.nextInt(-level, level + 1) * 1.7).toInt().toShort() }

    /** Something the volume mistakes for voice: a loud note with a little noise. */
    fun voice(ms: Int, level: Int = 4000): ShortArray =
        ShortArray(SAMPLE_RATE * ms / 1000) { i ->
            (level * sin(2 * PI * 180 * i / SAMPLE_RATE) * 1.41 + random.nextInt(-60, 61)).toInt().toShort()
        }

    /** Fake speech: [voice] for 400 ms and silence for 200 ms, over and over. */
    fun speechLike(ms: Int): ShortArray {
        val word = voice(400) + noise(200)
        return ShortArray(SAMPLE_RATE * ms / 1000) { word[it % word.size] }
    }

    operator fun ShortArray.plus(other: ShortArray): ShortArray = ShortArray(size + other.size) {
        if (it < size) this[it] else other[it - size]
    }

    /** The lab recordings live outside git: whoever does not have them skips those tests. */
    val recordings = File("../dev/word-lab/recordings")

    /** A 16-bit mono WAV, like the lab's. */
    fun readWav(file: File): ShortArray {
        val bytes = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        while (offset + 8 <= bytes.limit()) {
            val id = String(file.readBytes().copyOfRange(offset, offset + 4), Charsets.US_ASCII)
            val size = bytes.getInt(offset + 4)
            if (id == "data") {
                val data = bytes.duplicate().order(ByteOrder.LITTLE_ENDIAN).position(offset + 8) as ByteBuffer
                return ShortArray(size / 2).also { data.asShortBuffer().get(it) }
            }
            offset += 8 + size + (size and 1)
        }
        error("$file is not a WAV")
    }

    /** Splits the audio into 100 ms chunks, like listening does. */
    fun chunks(audio: ShortArray): List<ShortArray> =
        (0 until audio.size / CHUNK_SAMPLES).map { audio.copyOfRange(it * CHUNK_SAMPLES, (it + 1) * CHUNK_SAMPLES) }
}
