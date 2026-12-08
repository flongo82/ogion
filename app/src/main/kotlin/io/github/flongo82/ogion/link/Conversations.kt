package io.github.flongo82.ogion.link

import io.github.flongo82.ogion.agents.Agent
import java.util.concurrent.ConcurrentHashMap

/**
 * The ongoing conversation with each agent, from one turn to the next: without it, "sì", "no"
 * and "annulla" would not reach the right conversation. [idleMs] after the last reply it
 * starts over.
 */
class Conversations(
    private val idleMs: Long = IDLE_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Entry(val conversation: Conversation, val at: Long)

    private val current = ConcurrentHashMap<Agent, Entry>()

    /** The conversation to continue with [agent], or null if none or too much time has passed. */
    fun get(agent: Agent): Conversation? {
        val entry = current[agent] ?: return null
        if (clock() - entry.at < idleMs) return entry.conversation
        current.remove(agent, entry)
        return null
    }

    /** After a reply: the conversation to continue, or null to start over. */
    fun update(agent: Agent, conversation: Conversation?) {
        if (conversation == null) current.remove(agent) else current[agent] = Entry(conversation, clock())
    }

    companion object {
        /** 5 minutes of silence. */
        const val IDLE_MS = 5 * 60_000L
    }
}
