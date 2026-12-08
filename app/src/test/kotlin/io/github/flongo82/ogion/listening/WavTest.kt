package io.github.flongo82.ogion.listening

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavTest {
    @Test
    fun `writes a WAV that the lab can read`() {
        val pcm = TestAudio.voice(250) + TestAudio.noise(100)
        val file = File.createTempFile("call", ".wav").apply { deleteOnExit() }
        Wav.write(file, pcm)

        val header = ByteBuffer.wrap(file.readBytes(), 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(44 + pcm.size * 2L, file.length())
        assertEquals(1.toShort(), header.getShort(22)) // mono
        assertEquals(SAMPLE_RATE, header.getInt(24))
        assertEquals(16.toShort(), header.getShort(34))
        assertArrayEquals(pcm, TestAudio.readWav(file))
        assertFalse(File(file.path + ".part").exists())
    }

    private operator fun ShortArray.plus(other: ShortArray) = with(TestAudio) { this@plus.plus(other) }
}
