package io.github.flongo82.ogion.listening

import io.github.flongo82.ogion.listening.TestAudio.plus
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class SpeechGateTest {
    private fun flags(gate: SpeechGate, audio: ShortArray): List<Boolean> =
        TestAudio.chunks(audio).flatMap { gate.accept(it, it.size).toList() }

    @Test
    fun `tells voice from background noise`() {
        val gate = SpeechGate()
        val result = flags(gate, TestAudio.noise(3000) + TestAudio.voice(1000) + TestAudio.noise(1000))
        val noise = result.take(150)
        val voice = result.subList(150, 200)
        assertTrue("noise taken for voice: ${noise.count { it }}", noise.count { it } == 0)
        assertTrue("voice lost: ${voice.count { !it }}", voice.count { !it } <= 1)
    }

    @Test
    fun `a constant sound is no longer voice after a few seconds`() {
        val gate = SpeechGate()
        val result = flags(gate, TestAudio.noise(2000) + TestAudio.voice(6000))
        assertTrue(result.takeLast(50).none { it })
    }

    @Test
    fun `adapts to a noisier room`() {
        val gate = SpeechGate()
        val result = flags(gate, TestAudio.noise(2000, level = 60) + TestAudio.noise(6000, level = 800))
        // After a few seconds, the louder noise is no longer voice.
        assertTrue(result.takeLast(100).none { it })
    }

    @Test
    fun `when speaking continuously the background noise stays low`() {
        val gate = SpeechGate()
        flags(gate, TestAudio.noise(3000))
        val result = flags(gate, TestAudio.speechLike(10_000))
        assertTrue("after 10 s of speech the voice is no longer heard", result.takeLast(30).count { it } >= 18)
    }

    @Test
    fun `in my reading recordings no pause closes the message too early`() {
        val file = File(TestAudio.recordings, "speech/01.wav")
        assumeTrue("lab recordings missing", file.isFile)
        val result = flags(SpeechGate(), TestAudio.readWav(file))
        val start = result.indexOf(true)
        val end = result.lastIndexOf(true)
        var longest = 0
        var run = 0
        for (i in start..end) {
            run = if (result[i]) 0 else run + 1
            longest = maxOf(longest, run)
        }
        // Reading aloud one also stops for a long time: here it is enough that the longest pauses
        // stay under 3 seconds, and that voice is most of the time.
        assertTrue("pause of ${longest * 20} ms", longest * SpeechGate.FRAME_MS < 3000)
        assertTrue("too little voice", result.subList(start, end).count { it } > (end - start) / 2)
    }

    @Test
    fun `in my recordings the name alone is voice`() {
        val dir = File(TestAudio.recordings, "bartimeus")
        assumeTrue("lab recordings missing", dir.isDirectory)
        dir.listFiles { f -> f.extension == "wav" }!!.sorted().forEach { file ->
            val result = flags(SpeechGate(), TestAudio.readWav(file))
            val speechMs = result.count { it } * SpeechGate.FRAME_MS
            assertTrue("${file.name}: voice $speechMs ms", speechMs in 300..2000)
        }
    }
}
