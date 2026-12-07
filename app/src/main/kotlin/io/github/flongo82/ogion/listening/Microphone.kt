package io.github.flongo82.ogion.listening

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder

/** Sampling rate: that of Vosk's models (and, later on, of microWakeWord). */
const val SAMPLE_RATE = 16_000

/** 100 ms chunks: small enough to respond soon, large enough to cost little. */
const val CHUNK_SAMPLES = SAMPLE_RATE / 10

/**
 * The microphone, mono at 16 bit. The VOICE_RECOGNITION source is meant for speech
 * recognition: no automatic gain control nor other effects.
 * It must be created only with the microphone permission already granted (whoever starts the
 * service checks it).
 */
@SuppressLint("MissingPermission")
class Microphone : AutoCloseable {
    private val record: AudioRecord

    init {
        val minBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBytes, SAMPLE_RATE * 2), // at least half a second of margin
        )
        check(record.state == AudioRecord.STATE_INITIALIZED) { "The microphone does not open" }
    }

    fun start() = record.startRecording()

    /** Reads an audio chunk (blocking). Returns the samples read, or a negative error code. */
    fun read(buffer: ShortArray): Int = record.read(buffer, 0, buffer.size)

    override fun close() {
        if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
        record.release()
    }
}
