package io.github.flongo82.ogion.listening

import android.os.SystemClock
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Where the listening audio comes from: the microphone or, for tests, a file. */
interface AudioSource : AutoCloseable {
    fun start()

    /** Reads an audio chunk (blocking). Returns the samples read, or a negative error code. */
    fun read(buffer: ShortArray): Int
}

/**
 * For tests on the phone, development build only: a WAV file (mono, 16 bit,
 * 16 kHz) read at real-time pace, as if it came from the microphone, and then silence
 * with a faint noise, like that of a real microphone.
 */
class WavSource(file: File) : AudioSource {
    private val samples: ShortArray
    private var position = 0
    private var startedAt = 0L
    private var delivered = 0L

    init {
        RandomAccessFile(file, "r").use { raf ->
            val bytes = ByteArray(raf.length().toInt()).also { raf.readFully(it) }
            val data = dataChunk(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN))
            samples = ShortArray(data.remaining() / 2).also { data.asShortBuffer().get(it) }
        }
    }

    /** The WAV "data" chunk, skipping the other header chunks. */
    private fun dataChunk(wav: ByteBuffer): ByteBuffer {
        var offset = 12
        while (offset + 8 <= wav.limit()) {
            val id = String(ByteArray(4) { wav.get(offset + it) }, Charsets.US_ASCII)
            val size = wav.getInt(offset + 4)
            if (id == "data") {
                return wav.duplicate().order(ByteOrder.LITTLE_ENDIAN).position(offset + 8).limit(minOf(wav.limit(), offset + 8 + size)) as ByteBuffer
            }
            offset += 8 + size + (size and 1)
        }
        error("The file is not a valid WAV")
    }

    override fun start() {
        startedAt = SystemClock.elapsedRealtime()
    }

    override fun read(buffer: ShortArray): Int {
        val due = startedAt + (delivered + buffer.size) * 1000 / SAMPLE_RATE
        val wait = due - SystemClock.elapsedRealtime()
        if (wait > 0) Thread.sleep(wait)
        for (i in buffer.indices) {
            buffer[i] = if (position < samples.size) samples[position++] else random.nextInt(-HISS, HISS + 1).toShort()
        }
        delivered += buffer.size
        return buffer.size
    }

    override fun close() = Unit

    private companion object {
        val random = kotlin.random.Random(0)
        const val HISS = 120
    }
}
