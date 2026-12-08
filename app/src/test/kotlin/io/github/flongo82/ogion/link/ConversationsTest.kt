package io.github.flongo82.ogion.link

import io.github.flongo82.ogion.agents.Agent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConversationsTest {
    private var now = 1_000_000L
    private val conversations = Conversations(clock = { now })

    @Test
    fun `the conversation continues until 5 minutes of silence pass`() {
        assertNull(conversations.get(Agent.BARTIMAEUS))
        conversations.update(Agent.BARTIMAEUS, Conversation("01jconv"))
        now += Conversations.IDLE_MS - 1
        assertEquals(Conversation("01jconv"), conversations.get(Agent.BARTIMAEUS))
        now += 1
        assertNull(conversations.get(Agent.BARTIMAEUS))
    }

    @Test
    fun `every reply restarts the 5 minutes`() {
        conversations.update(Agent.BARTIMAEUS, Conversation("01jconv"))
        now += 4 * 60_000L
        conversations.update(Agent.BARTIMAEUS, Conversation("01jconv"))
        now += 4 * 60_000L
        assertEquals(Conversation("01jconv"), conversations.get(Agent.BARTIMAEUS))
    }

    @Test
    fun `without a conversation it starts over, and each agent has its own`() {
        conversations.update(Agent.BARTIMAEUS, Conversation("01jconv"))
        conversations.update(Agent.SAZED, Conversation("other"))
        conversations.update(Agent.BARTIMAEUS, null)
        assertNull(conversations.get(Agent.BARTIMAEUS))
        assertEquals(Conversation("other"), conversations.get(Agent.SAZED))
    }
}
