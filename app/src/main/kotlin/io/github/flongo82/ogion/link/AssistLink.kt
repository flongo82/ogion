package io.github.flongo82.ogion.link

import io.github.flongo82.ogion.link.AssistProtocol.Message
import io.github.flongo82.ogion.link.AssistProtocol.RunEvent
import io.github.flongo82.ogion.link.LinkFailure.Reason
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/** Where Home Assistant is and which user talks to it. */
data class AssistConfig(
    /** http://… or https://…, without a trailing /. */
    val url: String,
    /** The long-lived token of the user who speaks: that user decides what can be controlled. */
    val token: String,
    /** The Assist pipeline; empty, HA's preferred one. To change agent just change pipeline. */
    val pipeline: String = "",
)

/**
 * An agent inside Home Assistant, like Bartimaeus: Ogion sends it the voice and HA does all
 * the rest, transcription, agent and reply, with an Assist pipeline over the WebSocket API.
 * Each turn opens a connection, authenticates, starts the pipeline and closes it at the end.
 *
 * With voice the pipeline starts from transcription ("stt"): the voice chunks go to HA while
 * they are being recorded, and when HA notices the phrase has ended (stt-vad-end) Ogion stops
 * sending them. With text it starts from the agent ("intent"). For now the reply is text
 * only: with Piper the audio will come too (end_stage "tts").
 */
class AssistLink(
    private val config: AssistConfig,
    private val transport: WebSocketTransport = OkHttpTransport(),
    private val timeoutMs: Long = TIMEOUT_MS,
) : AgentLink {
    override val accepts = setOf(Kind.AUDIO, Kind.TEXT)
    override val replies = setOf(Kind.TEXT)

    private sealed interface Incoming {
        class Text(val raw: String) : Incoming
        class Closed(val reason: String, val error: Throwable?) : Incoming
    }

    override suspend fun send(input: Input, conversation: Conversation?): Reply {
        val inbox = Channel<Incoming>(Channel.UNLIMITED)
        val connection = try {
            transport.open(
                AssistProtocol.websocketUrl(config.url),
                object : WebSocketTransport.Listener {
                    override fun onMessage(text: String) {
                        inbox.trySend(Incoming.Text(text))
                    }

                    override fun onClosed(reason: String) {
                        inbox.trySend(Incoming.Closed(reason, null))
                    }

                    override fun onFailure(error: Throwable) {
                        inbox.trySend(Incoming.Closed(error.toString(), error))
                    }
                },
            )
        } catch (e: Exception) {
            (input as? Input.Audio)?.stream?.fail()
            throw LinkFailure(Reason.UNREACHABLE, "Home Assistant unreachable: $e", e)
        }
        var replied = false
        try {
            return withTimeout(timeoutMs) { converse(connection, inbox, input, conversation) }.also { replied = true }
        } catch (e: TimeoutCancellationException) {
            throw LinkFailure(Reason.TIMEOUT, "Home Assistant did not reply within ${timeoutMs / 1000} s", e)
        } finally {
            // If something breaks off, whoever is recording must stop: nobody is listening any more.
            (input as? Input.Audio)?.stream?.let { if (replied) it.stopByAgent() else it.fail() }
            connection.close()
            inbox.close()
        }
    }

    private suspend fun converse(
        connection: WebSocketTransport.Connection,
        inbox: Channel<Incoming>,
        input: Input,
        conversation: Conversation?,
    ): Reply = coroutineScope {
        suspend fun next(): Message = when (val incoming = inbox.receive()) {
            is Incoming.Text -> AssistProtocol.parse(incoming.raw)
            is Incoming.Closed -> throw LinkFailure(Reason.UNREACHABLE, "Connection to Home Assistant ${incoming.reason}", incoming.error)
        }

        val first = next()
        if (first != Message.AuthRequired) throw LinkFailure(Reason.AGENT, "Home Assistant does not ask for authentication: $first")
        connection.send(AssistProtocol.auth(config.token))
        when (val auth = next()) {
            Message.AuthOk -> Unit
            is Message.AuthInvalid -> throw LinkFailure(Reason.REFUSED, "Token rejected by Home Assistant: ${auth.message}")
            else -> throw LinkFailure(Reason.AGENT, "Unexpected reply to authentication: $auth")
        }

        val id = RUN_ID
        val text = (input as? Input.Text)?.text
        connection.send(AssistProtocol.run(id, text, config.pipeline, conversation?.id))

        var sender: Job? = null
        var heard: String? = null
        var intent: RunEvent.IntentEnd? = null
        var audioUrl: String? = null
        try {
            while (true) {
                when (val message = next()) {
                    is Message.Result -> if (message.id == id && !message.success) {
                        throw LinkFailure(
                            AssistProtocol.reasonFor(message.code),
                            "Pipeline rejected by Home Assistant: ${message.code}: ${message.message}",
                        )
                    }
                    is Message.Event -> if (message.id == id) {
                        when (val event = message.event) {
                            is RunEvent.RunStart -> if (input is Input.Audio) {
                                val handler = event.handlerId
                                    ?: throw LinkFailure(Reason.AGENT, "The pipeline does not accept voice: the handler is missing")
                                sender = launch { stream(connection, handler, input.stream) }
                            }
                            RunEvent.SttVadEnd -> {
                                (input as? Input.Audio)?.stream?.stopByAgent()
                                sender?.cancel()
                            }
                            is RunEvent.SttEnd -> heard = event.text
                            is RunEvent.IntentEnd -> intent = event
                            is RunEvent.TtsEnd -> audioUrl = event.url
                            is RunEvent.Error -> throw LinkFailure(
                                AssistProtocol.reasonFor(event.code),
                                "Pipeline error: ${event.code}: ${event.message}",
                            )
                            RunEvent.RunEnd -> break
                            else -> Unit
                        }
                    }
                    else -> Unit
                }
            }
        } finally {
            sender?.cancel()
        }
        Reply(
            text = intent?.speech,
            conversation = (intent?.conversationId ?: conversation?.id)?.let { Conversation(it) },
            expectsReply = intent?.continueConversation == true,
            audioUrl = audioUrl,
            heard = heard,
            expects = intent?.expects,
            outcome = intent?.outcome,
        )
    }

    /** Sends the voice to HA as it arrives; if it ends before HA notices, closes with the empty chunk. */
    private suspend fun stream(connection: WebSocketTransport.Connection, handler: Int, audio: AudioStream) {
        while (true) {
            val chunk = audio.read() ?: break
            connection.send(AssistProtocol.audioFrame(handler, chunk))
        }
        if (!audio.stoppedByAgent && currentCoroutineContext().isActive) connection.send(AssistProtocol.endFrame(handler))
    }

    private companion object {
        const val RUN_ID = 1
        /**
         * From the call to the reply: the wait for speech to start, the voice (at most 30
         * seconds) and the agent, which takes 2-3 seconds with Claude.
         */
        const val TIMEOUT_MS = 60_000L
    }
}
