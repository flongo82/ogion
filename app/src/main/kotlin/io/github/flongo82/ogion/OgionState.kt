package io.github.flongo82.ogion

import io.github.flongo82.ogion.agents.Agent
import io.github.flongo82.ogion.wakeword.Detection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** The listening state, shared between the service and the screen (same process). */
object OgionState {
    enum class Status { STOPPED, PREPARING, LISTENING }

    data class Call(val timeMillis: Long, val agent: Agent, val heard: String)

    /**
     * The last exchange with an agent: what reached it, what it replied, in which
     * conversation, whether it expects a reply; or else what went wrong.
     */
    data class Exchange(
        val agent: Agent,
        val sent: String?,
        val reply: String?,
        val conversationId: String?,
        val expectsReply: Boolean,
        val error: String?,
        val timeMillis: Long = System.currentTimeMillis(),
    )

    private const val MAX_CALLS = 20

    private val _status = MutableStateFlow(Status.STOPPED)
    val status: StateFlow<Status> = _status.asStateFlow()

    private val _heard = MutableStateFlow("")
    val heard: StateFlow<String> = _heard.asStateFlow()

    private val _calls = MutableStateFlow<List<Call>>(emptyList())
    val calls: StateFlow<List<Call>> = _calls.asStateFlow()

    private val _recordingFor = MutableStateFlow<Agent?>(null)
    /** The agent a message is being recorded for, if any. */
    val recordingFor: StateFlow<Agent?> = _recordingFor.asStateFlow()

    private val _silenced = MutableStateFlow(false)
    /** True if Android has silenced the microphone (it happens during phone calls). */
    val silenced: StateFlow<Boolean> = _silenced.asStateFlow()

    private val _exchange = MutableStateFlow<Exchange?>(null)
    val exchange: StateFlow<Exchange?> = _exchange.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    fun setStatus(status: Status) {
        _status.value = status
        if (status != Status.STOPPED) _error.value = null
        if (status == Status.STOPPED) {
            _heard.value = ""
            _recordingFor.value = null
            _silenced.value = false
        }
    }

    fun setHeard(text: String) {
        _heard.value = text
    }

    fun setSilenced(silenced: Boolean) {
        _silenced.value = silenced
    }

    fun setRecordingFor(agent: Agent?) {
        _recordingFor.value = agent
    }

    fun setExchange(exchange: Exchange) {
        _exchange.value = exchange
    }

    fun setError(message: String) {
        _error.value = message
    }

    fun addCall(detection: Detection) {
        val call = Call(System.currentTimeMillis(), detection.agent, detection.heard)
        _calls.update { (listOf(call) + it).take(MAX_CALLS) }
    }
}
