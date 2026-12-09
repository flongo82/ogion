package io.github.flongo82.ogion.link

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A fake Home Assistant behind a fake WebSocket: it replies like the real one (HA 2026.11.1),
 * following each test's script, and keeps everything it receives.
 */
private class FakeHomeAssistant(
    private val greet: Boolean = true,
    private val token: String = TOKEN,
    private val openError: Exception? = null,
    /** What HA does when the pipeline starts: [id] of the command and the command. */
    private val onRun: FakeHomeAssistant.(id: Int, run: JSONObject) -> Unit = { _, _ -> },
    /** What HA does when a chunk of voice arrives. */
    private val onFrame: FakeHomeAssistant.(frame: ByteArray) -> Unit = {},
) : WebSocketTransport {
    val texts = CopyOnWriteArrayList<JSONObject>()
    val frames = CopyOnWriteArrayList<ByteArray>()
    var url: String? = null
    @Volatile var closed = false
    private lateinit var listener: WebSocketTransport.Listener

    val run: JSONObject get() = texts.first { it.getString("type") == "assist_pipeline/run" }

    override fun open(url: String, listener: WebSocketTransport.Listener): WebSocketTransport.Connection {
        openError?.let { throw it }
        this.url = url
        this.listener = listener
        if (greet) say("""{"type":"auth_required","ha_version":"2026.11.1"}""")
        return object : WebSocketTransport.Connection {
            override fun send(text: String): Boolean {
                val json = JSONObject(text)
                texts += json
                when (json.getString("type")) {
                    "auth" -> if (json.getString("access_token") == token) {
                        say("""{"type":"auth_ok","ha_version":"2026.11.1"}""")
                    } else {
                        say("""{"type":"auth_invalid","message":"Invalid access token or password"}""")
                    }
                    "assist_pipeline/run" -> onRun(json.getInt("id"), json)
                }
                return true
            }

            override fun send(bytes: ByteArray): Boolean {
                frames += bytes
                onFrame(bytes)
                return true
            }

            override fun close() {
                closed = true
            }
        }
    }

    fun say(raw: String) = listener.onMessage(raw)

    fun hangUp() = listener.onFailure(IOException("Connection reset"))

    fun result(id: Int) = say("""{"id":$id,"type":"result","success":true,"result":null}""")

    fun event(id: Int, type: String, data: String = "{}") =
        say("""{"id":$id,"type":"event","event":{"type":"$type","data":$data,"timestamp":"2026-12-08T10:00:00+00:00"}}""")

    fun runStart(id: Int, handler: Int?) =
        event(id, "run-start", """{"pipeline":"01jbartimaeus","language":"it","runner_data":{"stt_binary_handler_id":$handler,"timeout":300}}""")

    /** From transcription to the end: the agent replies [speech] in conversation [conversation]. */
    fun answer(
        id: Int, heard: String?, speech: String, conversation: String, continueConversation: Boolean = false,
        extra: String = "null",
    ) {
        if (heard != null) event(id, "stt-end", """{"stt_output":{"text":"$heard"}}""")
        event(id, "intent-start", """{"engine":"conversation.bartimaeus","language":"it","intent_input":"$heard"}""")
        event(id, "intent-end", """{"intent_output":{"response":{"speech":{"plain":{"speech":"$speech","extra_data":$extra}},
            "language":"it","response_type":"action_done"},"conversation_id":"$conversation",
            "continue_conversation":$continueConversation},"processed_locally":false}""")
        event(id, "run-end", "null")
    }

    companion object {
        const val TOKEN = "test-token"
    }
}

class AssistLinkTest {
    private val config = AssistConfig("http://127.0.0.1:8123", FakeHomeAssistant.TOKEN)

    private fun failure(block: suspend () -> Unit): LinkFailure = runBlocking {
        try {
            block()
            fail("should have failed")
            throw AssertionError()
        } catch (e: LinkFailure) {
            e
        }
    }

    private fun chunk(vararg samples: Short) = samples

    @Test
    fun `with text it authenticates, starts the pipeline and returns the reply`() = runBlocking {
        val ha = FakeHomeAssistant(onRun = { id, _ ->
            result(id)
            runStart(id, null)
            answer(id, null, "Era solo una prova.", "01jconv")
        })
        val reply = AssistLink(config, ha).send(Input.Text("spegni tutto"), null)

        assertEquals("ws://127.0.0.1:8123/api/websocket", ha.url)
        assertEquals("auth", ha.texts[0].getString("type"))
        assertEquals(FakeHomeAssistant.TOKEN, ha.texts[0].getString("access_token"))
        assertEquals("intent", ha.run.getString("start_stage"))
        assertEquals("spegni tutto", ha.run.getJSONObject("input").getString("text"))
        assertFalse(ha.run.has("conversation_id"))
        assertEquals("Era solo una prova.", reply.text)
        assertEquals(Conversation("01jconv"), reply.conversation)
        assertFalse(reply.expectsReply)
        assertNull(reply.heard)
        assertTrue("the connection must be closed at the end of the turn", ha.closed)
    }

    @Test
    fun `the conversation moves on to the next turn and the agent can expect a reply`() = runBlocking {
        val ha = FakeHomeAssistant(onRun = { id, run ->
            result(id)
            runStart(id, null)
            answer(id, null, "Sei sicuro?", run.getString("conversation_id"), continueConversation = true,
                extra = """{"outcome":"confirm","expects":"yes_no"}""")
        })
        val link = AssistLink(config.copy(pipeline = "01jbartimaeus"), ha)
        val reply = link.send(Input.Text("spegni tutte le luci"), Conversation("01jconv"))

        assertEquals("01jconv", ha.run.getString("conversation_id"))
        assertEquals("01jbartimaeus", ha.run.getString("pipeline"))
        assertEquals(Conversation("01jconv"), reply.conversation)
        assertTrue(reply.expectsReply)
        assertEquals(Expects.YES_NO, reply.expects)
        assertEquals("confirm", reply.outcome)
    }

    @Test
    fun `if HA gives no conversation the previous one stays`() = runBlocking {
        val ha = FakeHomeAssistant(onRun = { id, _ ->
            result(id)
            event(id, "intent-end", """{"intent_output":{"response":{"speech":{"plain":{"speech":"Fatto."}}}}}""")
            event(id, "run-end", "null")
        })
        val reply = AssistLink(config, ha).send(Input.Text("sì"), Conversation("01jconv"))
        assertEquals(Conversation("01jconv"), reply.conversation)
        assertEquals("Fatto.", reply.text)
    }

    @Test
    fun `the voice goes to HA in chunks until HA hears the end of the phrase`() = runBlocking {
        val stream = AudioStream()
        stream.write(chunk(1, 2))
        stream.write(chunk(3, 4))
        stream.write(chunk(-1, 0x1234))
        val ha = FakeHomeAssistant(
            onRun = { id, _ ->
                result(id)
                runStart(id, 7)
                event(id, "stt-start", """{"engine":"stt.faster_whisper","metadata":{"language":"it"}}""")
            },
            onFrame = {
                if (frames.size == 1) event(1, "stt-vad-start", """{"timestamp":0}""")
                // At the third chunk HA hears the silence: the phrase is over.
                if (frames.size == 3) {
                    event(1, "stt-vad-end", """{"timestamp":1200}""")
                    answer(1, "accendi la luce", "Fatto, era solo una prova.", "01jconv")
                }
            },
        )
        val reply = AssistLink(config, ha).send(Input.Audio(stream), null)

        assertEquals("stt", ha.run.getString("start_stage"))
        assertEquals(16_000, ha.run.getJSONObject("input").getInt("sample_rate"))
        assertEquals(3, ha.frames.size)
        assertArrayEquals(byteArrayOf(7, 1, 0, 2, 0), ha.frames[0])
        assertArrayEquals(byteArrayOf(7, 0xFF.toByte(), 0xFF.toByte(), 0x34, 0x12), ha.frames[2])
        assertTrue("Ogion must stop recording", stream.stoppedByAgent)
        assertFalse("the reply arrived", stream.failed)
        assertTrue(stream.closed)
        assertEquals("accendi la luce", reply.heard)
        assertEquals("Fatto, era solo una prova.", reply.text)
        // More voice after the end goes nowhere.
        stream.write(chunk(5, 6))
        assertEquals(3, ha.frames.size)
    }

    @Test
    fun `if Ogion hears the end before HA it closes the voice with the empty chunk`() = runBlocking {
        val stream = AudioStream()
        stream.write(chunk(1, 2))
        stream.write(chunk(3, 4))
        stream.close()
        val ha = FakeHomeAssistant(
            onRun = { id, _ ->
                result(id)
                runStart(id, 2)
            },
            onFrame = { frame -> if (frame.size == 1) answer(1, "no", "Va bene, lascio stare.", "01jconv") },
        )
        val reply = AssistLink(config, ha).send(Input.Audio(stream), Conversation("01jconv"))

        assertEquals(3, ha.frames.size)
        assertArrayEquals(byteArrayOf(2), ha.frames.last())
        assertFalse(stream.stoppedByAgent)
        assertEquals("no", reply.heard)
        assertEquals("Va bene, lascio stare.", reply.text)
    }

    @Test
    fun `a reply without a sentence is not an error`() = runBlocking {
        val stream = AudioStream()
        stream.write(chunk(1, 2))
        stream.close()
        val ha = FakeHomeAssistant(
            onRun = { id, _ ->
                result(id)
                runStart(id, 1)
            },
            onFrame = { frame ->
                if (frame.size == 1) {
                    event(1, "stt-end", """{"stt_output":{"text":"No."}}""")
                    event(1, "intent-end", """{"intent_output":{"response":{"speech":{},"language":"it"},"conversation_id":"01jconv"}}""")
                    event(1, "run-end", "null")
                }
            },
        )
        val reply = AssistLink(config, ha).send(Input.Audio(stream), null)
        assertNull(reply.text)
        assertEquals("No.", reply.heard)
        assertEquals(Conversation("01jconv"), reply.conversation)
    }

    @Test
    fun `a rejected token`() {
        val ha = FakeHomeAssistant(token = "another-token")
        val failure = failure { AssistLink(config, ha).send(Input.Text("ciao"), null) }
        assertEquals(LinkFailure.Reason.REFUSED, failure.reason)
        assertTrue(ha.closed)
    }

    @Test
    fun `a pipeline that does not exist`() {
        val ha = FakeHomeAssistant(onRun = { id, _ ->
            say("""{"id":$id,"type":"result","success":false,"error":{"code":"pipeline-not-found","message":"Pipeline not found"}}""")
        })
        val failure = failure { AssistLink(config.copy(pipeline = "wrong"), ha).send(Input.Text("ciao"), null) }
        assertEquals(LinkFailure.Reason.AGENT, failure.reason)
        assertTrue(failure.message!!.contains("pipeline-not-found"))
    }

    @Test
    fun `no recognized word stops the recording`() {
        val stream = AudioStream()
        stream.write(chunk(0, 0))
        val ha = FakeHomeAssistant(
            onRun = { id, _ ->
                result(id)
                runStart(id, 1)
            },
            onFrame = { event(1, "error", """{"code":"stt-no-text-recognized","message":"No text recognized"}""") },
        )
        val failure = failure { AssistLink(config, ha).send(Input.Audio(stream), null) }
        assertEquals(LinkFailure.Reason.NOT_UNDERSTOOD, failure.reason)
        assertTrue(stream.stoppedByAgent)
        assertTrue(stream.failed)
        assertTrue(ha.closed)
    }

    @Test
    fun `HA unreachable`() {
        val stream = AudioStream()
        val ha = FakeHomeAssistant(openError = IOException("Connection refused"))
        val failure = failure { AssistLink(config, ha).send(Input.Audio(stream), null) }
        assertEquals(LinkFailure.Reason.UNREACHABLE, failure.reason)
        assertTrue(stream.stoppedByAgent)
        assertTrue("no reply will arrive: no message-recorded sound", stream.failed)
    }

    @Test
    fun `the connection drops halfway`() {
        val ha = FakeHomeAssistant(onRun = { id, _ ->
            result(id)
            hangUp()
        })
        val failure = failure { AssistLink(config, ha).send(Input.Text("ciao"), null) }
        assertEquals(LinkFailure.Reason.UNREACHABLE, failure.reason)
    }

    @Test
    fun `HA does not reply in time`() {
        val stream = AudioStream()
        val ha = FakeHomeAssistant(greet = false)
        val failure = failure { AssistLink(config, ha, timeoutMs = 300).send(Input.Audio(stream), null) }
        assertEquals(LinkFailure.Reason.TIMEOUT, failure.reason)
        assertTrue(stream.stoppedByAgent)
        assertTrue(stream.failed)
        assertTrue(ha.closed)
    }
}
