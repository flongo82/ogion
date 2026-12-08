package io.github.flongo82.ogion.listening

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DozeTest {
    private val chunk = SAMPLE_RATE / 10

    /** Gives [doze] the 100 ms chunks described by [pattern] ("v" voice, "." silence). */
    private fun run(doze: Doze, pattern: String): List<Doze.Step> = pattern.map { doze.next(it == 'v', chunk) }

    @Test
    fun `at start it listens, and after 2 seconds of silence it falls asleep closing the phrase`() {
        val doze = Doze()
        val steps = run(doze, ".".repeat(25))
        assertTrue(steps.take(19).all { it == Doze.Step.Listen })
        assertEquals(Doze.Step.Sleep, steps[19])
        assertTrue(steps.drop(20).all { it == Doze.Step.Skip })
        assertFalse(doze.awake)
    }

    @Test
    fun `voice wakes it up and makes it listen again to the second before`() {
        val doze = Doze()
        run(doze, ".".repeat(20) + ".".repeat(30))
        val wake = doze.next(true, chunk)
        assertEquals(Doze.Step.Wake(SAMPLE_RATE), wake)
        assertTrue(doze.awake)
    }

    @Test
    fun `if it slept briefly it listens again only to what it skipped`() {
        val doze = Doze()
        run(doze, ".".repeat(20) + "...")
        assertEquals(Doze.Step.Wake(4 * chunk), doze.next(true, chunk))
    }

    @Test
    fun `while someone speaks it stays awake, even with short pauses`() {
        val doze = Doze()
        val steps = run(doze, "vvv.....vv..........vvv...............v")
        assertTrue(steps.all { it == Doze.Step.Listen })
    }

    @Test
    fun `after the name and the pause it keeps listening to close the phrase`() {
        val doze = Doze()
        run(doze, ".".repeat(40))
        val steps = run(doze, "vvvv" + ".".repeat(25))
        assertTrue(steps[0] is Doze.Step.Wake)
        // Vosk closes a phrase after 0.5-1 s of silence: 2 seconds are enough.
        assertTrue(steps.subList(1, 23).all { it == Doze.Step.Listen })
        assertEquals(Doze.Step.Sleep, steps[23])
    }
}
