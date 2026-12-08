package io.github.flongo82.ogion.listening

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Mono 16-bit WAV file, at the listening rate: the word lab's format. */
object Wav {
    private const val HEADER_BYTES = 44

    fun write(file: File, pcm: ShortArray) {
        val dataBytes = pcm.size * 2
        val bytes = ByteBuffer.allocate(HEADER_BYTES + dataBytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(HEADER_BYTES - 8 + dataBytes)
            put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // length of the "fmt " chunk
            putShort(1) // PCM
            putShort(1) // mono
            putInt(SAMPLE_RATE)
            putInt(SAMPLE_RATE * 2) // bytes per second
            putShort(2) // bytes per sample
            putShort(16) // bits per sample
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataBytes)
            pcm.forEach { putShort(it) }
        }.array()
        val part = File(file.path + ".part")
        part.writeBytes(bytes)
        if (!part.renameTo(file)) error("Cannot save ${file.name}")
    }
}
