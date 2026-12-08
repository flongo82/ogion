package io.github.flongo82.ogion.listening

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class AudioRingTest {
    @Test
    fun `returns the audio from a position onwards`() {
        val ring = AudioRing(10)
        ring.write(ShortArray(4) { it.toShort() }, 4)
        ring.write(ShortArray(4) { (it + 4).toShort() }, 3)
        assertEquals(7L, ring.position)
        assertArrayEquals(shortArrayOf(2, 3, 4, 5, 6), ring.since(2))
    }

    @Test
    fun `forgets audio older than its capacity`() {
        val ring = AudioRing(5)
        repeat(3) { round -> ring.write(ShortArray(4) { (round * 4 + it).toShort() }, 4) }
        assertEquals(7L, ring.oldest)
        assertArrayEquals(shortArrayOf(7, 8, 9, 10, 11), ring.since(0))
        assertArrayEquals(shortArrayOf(10, 11), ring.since(10))
        assertEquals(0, ring.since(20).size)
    }

    @Test
    fun `returns a stretch, only where there is audio`() {
        val ring = AudioRing(5)
        ring.write(ShortArray(8) { it.toShort() }, 8)
        assertArrayEquals(shortArrayOf(4, 5), ring.slice(4, 6))
        assertArrayEquals(shortArrayOf(3, 4), ring.slice(0, 5)) // the rest is already forgotten
        assertArrayEquals(shortArrayOf(6, 7), ring.slice(6, 20)) // the rest has not arrived yet
        assertEquals(0, ring.slice(6, 2).size)
    }
}
