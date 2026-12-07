package io.github.flongo82.ogion.recording

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import io.github.flongo82.ogion.listening.SAMPLE_RATE
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Writes a voice note in Telegram's format: Opus in an OGG file, mono. Uses Android's Opus
 * encoder and OGG muxer (since Android 10), with no extra libraries.
 */
object OpusFile {
    /** 32 kbit/s: the voice stays clear and a minute takes about 240 kB. */
    private const val BIT_RATE = 32_000
    private const val TIMEOUT_US = 10_000L

    fun write(pcm: ShortArray, file: File) {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, SAMPLE_RATE, 1).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        val partial = File(file.path + ".part")
        var muxer: MediaMuxer? = null
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            muxer = MediaMuxer(partial.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)
            encode(codec, muxer, pcm)
            muxer.stop()
        } finally {
            runCatching { muxer?.release() }
            runCatching { codec.stop() }
            codec.release()
        }
        check(partial.renameTo(file)) { "Cannot save the voice note" }
    }

    private fun encode(codec: MediaCodec, muxer: MediaMuxer, pcm: ShortArray) {
        val bytes = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        bytes.asShortBuffer().put(pcm)
        var offset = 0
        var inputDone = false
        var track = -1
        val info = MediaCodec.BufferInfo()
        while (true) {
            if (!inputDone) {
                val index = codec.dequeueInputBuffer(TIMEOUT_US)
                if (index >= 0) {
                    val input = codec.getInputBuffer(index)!!
                    val size = minOf(input.remaining(), bytes.capacity() - offset)
                    input.put(bytes.array(), offset, size)
                    val timeUs = offset / 2 * 1_000_000L / SAMPLE_RATE
                    offset += size
                    inputDone = offset >= bytes.capacity()
                    val flags = if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                    codec.queueInputBuffer(index, 0, size, timeUs, flags)
                }
            }
            val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                }
                index >= 0 -> {
                    val output = codec.getOutputBuffer(index)!!
                    // The configuration data (OpusHead) reaches the muxer with the format.
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                        check(track >= 0) { "The Opus encoder did not provide the format" }
                        muxer.writeSampleData(track, output, info)
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }
}
