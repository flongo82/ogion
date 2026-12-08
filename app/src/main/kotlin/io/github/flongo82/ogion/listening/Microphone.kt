package io.github.flongo82.ogion.listening

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import java.util.concurrent.Executors

/** Sampling rate: that of Vosk's models (and, later on, of microWakeWord). */
const val SAMPLE_RATE = 16_000

/** 100 ms chunks: small enough to respond soon, large enough to cost little. */
const val CHUNK_SAMPLES = SAMPLE_RATE / 10

/**
 * The microphone, mono at 16 bit. The VOICE_RECOGNITION source is meant for speech
 * recognition: no automatic gain control nor other effects.
 * It must be created only with the microphone permission already granted (whoever starts the
 * service checks it).
 *
 * During phone calls Android mutes the microphone of other apps: only silence arrives.
 * [onSilenced] says so, when it starts and when it ends.
 */
@SuppressLint("MissingPermission")
class Microphone(private val onSilenced: (Boolean) -> Unit = {}) : AudioSource {
    private val record: AudioRecord
    private val callbacks = Executors.newSingleThreadExecutor()
    private val silencing = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
            configs.firstOrNull()?.let { onSilenced(it.isClientSilenced) }
        }
    }

    init {
        val minBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            // At least 4 seconds of margin: the second check of a name stops reading for
            // a few hundred milliseconds, and meanwhile the audio must be kept aside.
            maxOf(minBytes, SAMPLE_RATE * 2 * 4),
        )
        check(record.state == AudioRecord.STATE_INITIALIZED) { "The microphone does not open" }
        record.registerAudioRecordingCallback(callbacks, silencing)
    }

    override fun start() = record.startRecording()

    override fun read(buffer: ShortArray): Int = record.read(buffer, 0, buffer.size)

    override fun close() {
        record.unregisterAudioRecordingCallback(silencing)
        callbacks.shutdown()
        if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
        record.release()
    }
}
