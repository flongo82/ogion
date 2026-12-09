package io.github.flongo82.ogion.link

import io.github.flongo82.ogion.link.AssistProtocol.Message
import io.github.flongo82.ogion.link.AssistProtocol.RunEvent
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistProtocolTest {

    @Test
    fun `the websocket address follows http and https`() {
        assertEquals("ws://127.0.0.1:8123/api/websocket", AssistProtocol.websocketUrl("http://127.0.0.1:8123"))
        assertEquals("wss://home.example.org/api/websocket", AssistProtocol.websocketUrl("https://home.example.org/"))
        assertThrows(IllegalArgumentException::class.java) { AssistProtocol.websocketUrl("home.example.org") }
    }

    @Test
    fun `authentication with the user's token`() {
        val auth = JSONObject(AssistProtocol.auth("abc.def-ghi"))
        assertEquals("auth", auth.getString("type"))
        assertEquals("abc.def-ghi", auth.getString("access_token"))
    }

    @Test
    fun `with voice the pipeline starts from the transcription`() {
        val run = JSONObject(AssistProtocol.run(4, null, "", null))
        assertEquals(4, run.getInt("id"))
        assertEquals("assist_pipeline/run", run.getString("type"))
        assertEquals("stt", run.getString("start_stage"))
        assertEquals("intent", run.getString("end_stage"))
        assertEquals(16_000, run.getJSONObject("input").getInt("sample_rate"))
        assertFalse(run.getJSONObject("input").has("text"))
        // Without pipeline or conversation, HA uses the preferred one and opens a new one.
        assertFalse(run.has("pipeline"))
        assertFalse(run.has("conversation_id"))
    }

    @Test
    fun `with text it starts from the agent, in the given pipeline and conversation`() {
        val run = JSONObject(AssistProtocol.run(1, "accendi la luce", "01jbartimaeus", "01jconv"))
        assertEquals("intent", run.getString("start_stage"))
        assertEquals("accendi la luce", run.getJSONObject("input").getString("text"))
        assertFalse(run.getJSONObject("input").has("sample_rate"))
        assertEquals("01jbartimaeus", run.getString("pipeline"))
        assertEquals("01jconv", run.getString("conversation_id"))
    }

    @Test
    fun `voice chunks start with the handler and are little-endian`() {
        val frame = AssistProtocol.audioFrame(3, shortArrayOf(1, -2, 0x1234, 99), count = 3)
        assertArrayEquals(byteArrayOf(3, 1, 0, 0xFE.toByte(), 0xFF.toByte(), 0x34, 0x12), frame)
        assertArrayEquals(byteArrayOf(3), AssistProtocol.endFrame(3))
    }

    @Test
    fun `authentication and results`() {
        assertEquals(Message.AuthRequired, AssistProtocol.parse("""{"type":"auth_required","ha_version":"2026.11.1"}"""))
        assertEquals(Message.AuthOk, AssistProtocol.parse("""{"type":"auth_ok","ha_version":"2026.11.1"}"""))
        assertEquals(Message.AuthInvalid("Invalid access token or password"),
            AssistProtocol.parse("""{"type":"auth_invalid","message":"Invalid access token or password"}"""))
        assertEquals(Message.Result(1, true, null, null),
            AssistProtocol.parse("""{"id":1,"type":"result","success":true,"result":null}"""))
        assertEquals(Message.Result(1, false, "pipeline-not-found", "Pipeline not found: id=x"),
            AssistProtocol.parse("""{"id":1,"type":"result","success":false,"error":{"code":"pipeline-not-found","message":"Pipeline not found: id=x"}}"""))
    }

    private fun event(type: String, data: String = "{}"): RunEvent {
        val message = AssistProtocol.parse("""{"id":1,"type":"event","event":{"type":"$type","data":$data,"timestamp":"2026-12-08T10:00:00+00:00"}}""")
        assertTrue(message is Message.Event)
        assertEquals(1, (message as Message.Event).id)
        return message.event
    }

    @Test
    fun `the pipeline start gives the handler for the voice`() {
        assertEquals(RunEvent.RunStart(1), event("run-start",
            """{"pipeline":"01jbartimaeus","language":"it","conversation_id":"01jconv","runner_data":{"stt_binary_handler_id":1,"timeout":300}}"""))
        // Starting from text there is no handler.
        assertEquals(RunEvent.RunStart(null), event("run-start",
            """{"pipeline":"01jbartimaeus","language":"it","runner_data":{"stt_binary_handler_id":null,"timeout":300}}"""))
    }

    @Test
    fun `the transcription events`() {
        assertEquals(RunEvent.SttVadStart, event("stt-vad-start", """{"timestamp":1180}"""))
        assertEquals(RunEvent.SttVadEnd, event("stt-vad-end", """{"timestamp":3720}"""))
        assertEquals(RunEvent.SttEnd("accendi la luce della cucina"),
            event("stt-end", """{"stt_output":{"text":"accendi la luce della cucina"}}"""))
    }

    @Test
    fun `the agent's reply, with the conversation and whether it expects a reply`() {
        val data = """{"intent_output":{"response":{"speech":{"plain":{"speech":"Sei sicuro? È la luce di tutta la casa.","extra_data":null}},
            "card":{},"language":"it","response_type":"action_done","data":{"targets":[],"success":[],"failed":[]}},
            "conversation_id":"01jconv","continue_conversation":true},"processed_locally":false}"""
        assertEquals(RunEvent.IntentEnd("Sei sicuro? È la luce di tutta la casa.", "01jconv", true), event("intent-end", data))
    }

    @Test
    fun `what Bartimaeus expects and how it went`() {
        val data = """{"intent_output":{"response":{"speech":{"plain":{"speech":"Chiudo Tapparella soggiorno. Confermi?",
            "extra_data":{"outcome":"confirm","expects":"yes_no"}}},"language":"it"},
            "conversation_id":"01jconv","continue_conversation":true}}"""
        assertEquals(
            RunEvent.IntentEnd("Chiudo Tapparella soggiorno. Confermi?", "01jconv", true, Expects.YES_NO, "confirm"),
            event("intent-end", data),
        )
        val answer = """{"intent_output":{"response":{"speech":{"plain":{"speech":"Cosa vuoi fare?",
            "extra_data":{"outcome":"reply","expects":"answer"}}}},"continue_conversation":true}}"""
        assertEquals(Expects.ANSWER, (event("intent-end", answer) as RunEvent.IntentEnd).expects)
        // With an error Bartimaeus sends no extra_data; a value Ogion does not know counts as absent.
        val unknown = """{"intent_output":{"response":{"speech":{"plain":{"speech":"Ok.",
            "extra_data":{"outcome":"executed","expects":"forse"}}}}}}"""
        assertEquals(RunEvent.IntentEnd("Ok.", null, false, null, "executed"), event("intent-end", unknown))
    }

    @Test
    fun `a reply with neither text nor conversation`() {
        val data = """{"intent_output":{"response":{"speech":{"plain":{"speech":null}}},"conversation_id":null}}"""
        assertEquals(RunEvent.IntentEnd(null, null, false), event("intent-end", data))
    }

    @Test
    fun `a reply without a sentence, as after a no`() {
        // HA's agent sometimes returns no sentence: no plain, or no speech.
        assertEquals(RunEvent.IntentEnd(null, "01jconv", false), event("intent-end",
            """{"intent_output":{"response":{"speech":{},"card":{},"language":"it","response_type":"action_done"},"conversation_id":"01jconv"}}"""))
        assertEquals(RunEvent.IntentEnd(null, "01jconv", false), event("intent-end",
            """{"intent_output":{"response":{"language":"it"},"conversation_id":"01jconv","continue_conversation":false}}"""))
    }

    @Test
    fun `errors, reply audio, end and unknown events`() {
        assertEquals(RunEvent.Error("stt-no-text-recognized", "No text recognized"),
            event("error", """{"code":"stt-no-text-recognized","message":"No text recognized"}"""))
        assertEquals(RunEvent.TtsEnd("/api/tts_proxy/abc.mp3"),
            event("tts-end", """{"tts_output":{"media_id":"media-source://tts/x","url":"/api/tts_proxy/abc.mp3","mime_type":"audio/mpeg"}}"""))
        assertEquals(RunEvent.TtsEnd(null), event("tts-end", """{"tts_output":{"url":null}}"""))
        assertEquals(RunEvent.RunEnd, event("run-end", "null"))
        assertEquals(RunEvent.Other("intent-progress"), event("intent-progress", """{"chat_log_delta":{"content":"Fat"}}"""))
    }

    @Test
    fun `an unreadable message is an agent error`() {
        val failure = assertThrows(LinkFailure::class.java) { AssistProtocol.parse("<html>502 Bad Gateway</html>") }
        assertEquals(LinkFailure.Reason.AGENT, failure.reason)
    }

    @Test
    fun `the error codes decide the sentence`() {
        assertEquals(LinkFailure.Reason.NOT_UNDERSTOOD, AssistProtocol.reasonFor("stt-no-text-recognized"))
        assertEquals(LinkFailure.Reason.TIMEOUT, AssistProtocol.reasonFor("timeout"))
        assertEquals(LinkFailure.Reason.REFUSED, AssistProtocol.reasonFor("unauthorized"))
        assertEquals(LinkFailure.Reason.AGENT, AssistProtocol.reasonFor("intent-failed"))
        assertEquals(LinkFailure.Reason.AGENT, AssistProtocol.reasonFor(null))
    }

    @Test
    fun `null values do not become the word null`() {
        assertEquals(RunEvent.SttEnd(""), event("stt-end", """{"stt_output":{"text":null}}"""))
        assertEquals(RunEvent.Error("", ""), event("error", """{"code":null,"message":null}"""))
        assertNull((AssistProtocol.parse("""{"id":1,"type":"result","success":false,"error":{"code":null}}""")
            as Message.Result).code)
    }
}
