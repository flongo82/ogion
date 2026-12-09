package io.github.flongo82.ogion.link

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.util.concurrent.LinkedBlockingQueue

/**
 * How Ogion talks to an agent, whatever it is: the rest of Ogion (wake words, microphone,
 * sounds, voice) only knows this interface. One adapter for each way of reaching the
 * agents: [AssistLink] for those inside Home Assistant, like Bartimaeus.
 */
interface AgentLink {
    /** What the agent can receive. */
    val accepts: Set<Kind>

    /** What the agent can give back. */
    val replies: Set<Kind>

    /**
     * Sends [input] to the agent, inside [conversation] if there is one, and waits for the
     * reply. On error it throws [LinkFailure], with the details for the log.
     */
    suspend fun send(input: Input, conversation: Conversation?): Reply
}

enum class Kind { AUDIO, TEXT }

/** What Ogion sends to an agent. */
sealed interface Input {
    /** The voice, while it is being recorded: the same audio as Vosk, 16 kHz PCM, mono, 16 bit. */
    class Audio(val stream: AudioStream) : Input

    /** A written phrase: for tests, or for a text mode. */
    class Text(val text: String) : Input
}

/** A conversation with an agent: it keeps the turns together, so that "sì" or "annulla" reach the right one. */
data class Conversation(val id: String)

/**
 * An agent's reply. If there is [audioUrl] Ogion plays it, otherwise it speaks [text] with
 * the phone's text-to-speech. If [expectsReply], the agent expects a reply: Ogion reopens the
 * microphone right away, without a wake word.
 */
data class Reply(
    val text: String?,
    val conversation: Conversation?,
    val expectsReply: Boolean,
    /** The reply's audio, if the agent prepares it (with Piper): planned, not used yet. */
    val audioUrl: String? = null,
    /** What the agent understood of the voice, if it transcribes it itself: for the diary. */
    val heard: String? = null,
    /** The reply the agent expects, if it says so: decides the end-of-phrase silence and the sound. */
    val expects: Expects? = null,
    /** How it went per the agent ("executed", "confirm", "cancelled"…), if it says so: for the diary. */
    val outcome: String? = null,
)

/** What reply an agent expects after speaking. */
enum class Expects {
    /** A yes or a no: short phrases, the end can be heard sooner. */
    YES_NO,
    /** Any reply. */
    ANSWER,
    /** Nothing. */
    NOTHING,
}

/** An error talking to an agent: [reason] decides the spoken phrase, the message goes to the log. */
class LinkFailure(val reason: Reason, message: String, cause: Throwable? = null) : Exception(message, cause) {
    enum class Reason {
        /** No network, wrong address, dropped connection. */
        UNREACHABLE,
        /** The agent does not reply in time. */
        TIMEOUT,
        /** The token is not accepted. */
        REFUSED,
        /** The voice was not understood: no word recognized. */
        NOT_UNDERSTOOD,
        /** An error of the agent or of whoever hosts it. */
        AGENT,
    }
}

/**
 * The voice that goes to the agent while it is being recorded: whoever listens to the
 * microphone writes the chunks, and the adapter reads and sends them. If it is the agent that
 * notices the phrase has ended, or if something goes wrong, [stoppedByAgent] becomes true:
 * from then on Ogion stops recording.
 */
class AudioStream(
    /** Called when the agent says the phrase has ended, from its thread: the reply is about to come. */
    private val onStoppedByAgent: (() -> Unit)? = null,
) {
    private val chunks = LinkedBlockingQueue<ShortArray>()
    @Volatile private var ended = false

    /** True after [close] or [stopByAgent]: no further chunk will be read. */
    @Volatile var closed = false
        private set

    /** True if the agent wants no more audio: the phrase has ended, or the conversation broke off. */
    @Volatile var stoppedByAgent = false
        private set

    /** True if the exchange failed while one was speaking: no reply will come. */
    @Volatile var failed = false
        private set

    /** Adds a chunk of audio. After [close] it ignores it. */
    fun write(samples: ShortArray, count: Int = samples.size) {
        if (!closed && count > 0) chunks.add(samples.copyOf(count))
    }

    /** The voice has ended, according to Ogion. */
    fun close() {
        if (closed) return
        closed = true
        chunks.add(END)
    }

    /** The voice has ended, according to the agent. If Ogion had already closed it, no change. */
    fun stopByAgent() {
        if (closed) return
        stoppedByAgent = true
        close()
        onStoppedByAgent?.invoke()
    }

    /** Exchange failed: like [stopByAgent], but without announcing a reply that will not come. */
    fun fail() {
        if (closed) return
        failed = true
        stoppedByAgent = true
        close()
    }

    /** The next chunk, waiting for it; null when the voice has ended. */
    suspend fun read(): ShortArray? {
        if (ended) return null
        val chunk = runInterruptible(Dispatchers.IO) { chunks.take() }
        if (chunk === END) {
            ended = true
            return null
        }
        return chunk
    }

    private companion object {
        val END = ShortArray(0)
    }
}
