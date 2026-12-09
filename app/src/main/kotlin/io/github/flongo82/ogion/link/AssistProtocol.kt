package io.github.flongo82.ogion.link

import org.json.JSONException
import org.json.JSONObject

/**
 * The Home Assistant WebSocket API messages that [AssistLink] needs, verified on HA 2026.11.1:
 * authentication, starting an Assist pipeline ("assist_pipeline/run") and its events. Only
 * building and reading messages, without network: so it can be tested on its own.
 */
internal object AssistProtocol {
    const val SAMPLE_RATE = 16_000

    /** The WebSocket API address: ws:// or wss://, as HA is on http or https. */
    fun websocketUrl(baseUrl: String): String {
        val base = baseUrl.trimEnd('/')
        return when {
            base.startsWith("https://") -> "wss://" + base.removePrefix("https://")
            base.startsWith("http://") -> "ws://" + base.removePrefix("http://")
            else -> throw IllegalArgumentException("Home Assistant address without http:// or https://")
        } + "/api/websocket"
    }

    fun auth(token: String): String = JSONObject().put("type", "auth").put("access_token", token).toString()

    /**
     * Runs the pipeline up to the agent ("intent"): from voice ("stt") if [text] is null, from
     * text otherwise. Without [pipeline] HA uses the preferred one.
     */
    fun run(id: Int, text: String?, pipeline: String?, conversationId: String?): String {
        val input = if (text == null) JSONObject().put("sample_rate", SAMPLE_RATE) else JSONObject().put("text", text)
        return JSONObject()
            .put("id", id)
            .put("type", "assist_pipeline/run")
            .put("start_stage", if (text == null) "stt" else "intent")
            .put("end_stage", "intent")
            .put("input", input)
            .apply {
                if (!pipeline.isNullOrEmpty()) put("pipeline", pipeline)
                if (!conversationId.isNullOrEmpty()) put("conversation_id", conversationId)
            }
            .toString()
    }

    /** A voice chunk: the first byte is the pipeline's handler, then 16-bit little-endian PCM. */
    fun audioFrame(handlerId: Int, samples: ShortArray, count: Int = samples.size): ByteArray {
        val frame = ByteArray(1 + count * 2)
        frame[0] = handlerId.toByte()
        for (i in 0 until count) {
            val v = samples[i].toInt()
            frame[1 + 2 * i] = v.toByte()
            frame[2 + 2 * i] = (v shr 8).toByte()
        }
        return frame
    }

    /** The chunk with the handler only: the voice has ended. */
    fun endFrame(handlerId: Int): ByteArray = byteArrayOf(handlerId.toByte())

    sealed interface Message {
        data object AuthRequired : Message
        data object AuthOk : Message
        data class AuthInvalid(val message: String) : Message
        data class Result(val id: Int, val success: Boolean, val code: String?, val message: String?) : Message
        data class Event(val id: Int, val event: RunEvent) : Message
        data class Other(val type: String) : Message
    }

    sealed interface RunEvent {
        /** The pipeline started: [handlerId] handles the voice chunks (null if it starts from text). */
        data class RunStart(val handlerId: Int?) : RunEvent
        data object SttVadStart : RunEvent
        /** HA noticed by itself that the phrase has ended. */
        data object SttVadEnd : RunEvent
        data class SttEnd(val text: String) : RunEvent
        data class IntentEnd(
            val speech: String?,
            val conversationId: String?,
            val continueConversation: Boolean,
            val expects: Expects? = null,
            val outcome: String? = null,
        ) : RunEvent
        data class TtsEnd(val url: String?) : RunEvent
        data class Error(val code: String, val message: String) : RunEvent
        data object RunEnd : RunEvent
        data class Other(val type: String) : RunEvent
    }

    /** Reads a message from HA. Throws [LinkFailure] if it is not valid JSON. */
    fun parse(raw: String): Message {
        val json = try {
            JSONObject(raw)
        } catch (e: JSONException) {
            throw LinkFailure(LinkFailure.Reason.AGENT, "Unreadable message from Home Assistant", e)
        }
        return when (val type = json.optString("type")) {
            "auth_required" -> Message.AuthRequired
            "auth_ok" -> Message.AuthOk
            "auth_invalid" -> Message.AuthInvalid(json.text("message").orEmpty())
            "result" -> {
                val error = json.optJSONObject("error")
                Message.Result(json.optInt("id"), json.optBoolean("success"), error?.text("code"), error?.text("message"))
            }
            "event" -> Message.Event(json.optInt("id"), runEvent(json.optJSONObject("event") ?: JSONObject()))
            else -> Message.Other(type)
        }
    }

    private fun runEvent(event: JSONObject): RunEvent {
        val data = event.optJSONObject("data") ?: JSONObject()
        return when (val type = event.optString("type")) {
            "run-start" -> {
                val runner = data.optJSONObject("runner_data")
                RunEvent.RunStart(runner?.takeIf { it.has("stt_binary_handler_id") && !it.isNull("stt_binary_handler_id") }
                    ?.optInt("stt_binary_handler_id"))
            }
            "stt-vad-start" -> RunEvent.SttVadStart
            "stt-vad-end" -> RunEvent.SttVadEnd
            "stt-end" -> RunEvent.SttEnd(data.optJSONObject("stt_output")?.text("text").orEmpty())
            "intent-end" -> {
                val output = data.optJSONObject("intent_output") ?: JSONObject()
                val plain = output.optJSONObject("response")?.optJSONObject("speech")?.optJSONObject("plain")
                val speech = plain?.text("speech")
                // What Bartimaeus adds: {"outcome": "confirm", "expects": "yes_no"}.
                val extra = plain?.optJSONObject("extra_data")
                RunEvent.IntentEnd(
                    speech?.takeIf { it.isNotBlank() },
                    output.text("conversation_id")?.takeIf { it.isNotEmpty() },
                    output.optBoolean("continue_conversation"),
                    when (extra?.text("expects")) {
                        "yes_no" -> Expects.YES_NO
                        "answer" -> Expects.ANSWER
                        "nothing" -> Expects.NOTHING
                        else -> null
                    },
                    extra?.text("outcome")?.takeIf { it.isNotEmpty() },
                )
            }
            "tts-end" -> RunEvent.TtsEnd(data.optJSONObject("tts_output")?.text("url")?.takeIf { it.isNotEmpty() })
            "error" -> RunEvent.Error(data.text("code").orEmpty(), data.text("message").orEmpty())
            "run-end" -> RunEvent.RunEnd
            else -> RunEvent.Other(type)
        }
    }

    /**
     * The text of [key], or null if it is missing or null: on Android optString would return
     * "null", with the test library an empty string.
     */
    private fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key)

    /** What to say aloud for an HA error, from its code. */
    fun reasonFor(code: String?): LinkFailure.Reason = when {
        code == null -> LinkFailure.Reason.AGENT
        code == "stt-no-text-recognized" -> LinkFailure.Reason.NOT_UNDERSTOOD
        code == "timeout" -> LinkFailure.Reason.TIMEOUT
        code == "unauthorized" -> LinkFailure.Reason.REFUSED
        else -> LinkFailure.Reason.AGENT
    }
}
