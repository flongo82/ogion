package io.github.flongo82.ogion.agents

import io.github.flongo82.ogion.link.Expects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChimeTest {
    @Test
    fun `for Bartimaeus the mic reopens without a chime`() {
        assertNull(Chime.reopenSound(Agent.BARTIMAEUS, Expects.YES_NO))
        assertNull(Chime.reopenSound(Agent.BARTIMAEUS, Expects.ANSWER))
        assertNull(Chime.reopenSound(Agent.BARTIMAEUS, null))
    }

    @Test
    fun `for Sazed the reopen chimes stay as before`() {
        val yesNo = Chime.reopenSound(Agent.SAZED, Expects.YES_NO)!!
        assertEquals(listOf(880.0), yesNo.notes)
        assertEquals(90, yesNo.noteMs)
        for (expects in listOf(Expects.ANSWER, null)) {
            val answer = Chime.reopenSound(Agent.SAZED, expects)!!
            assertEquals(listOf(880.0, 0.0, 880.0), answer.notes)
            assertEquals(60, answer.noteMs)
        }
    }
}
