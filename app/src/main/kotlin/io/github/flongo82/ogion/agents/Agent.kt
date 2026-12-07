package io.github.flongo82.ogion.agents

/**
 * The agents Ogion can call. [connected]: whether Ogion records the message for it.
 * Bartimaeus will be once Home Assistant's Assist pipeline arrives.
 */
enum class Agent(val displayName: String, val connected: Boolean) {
    SAZED("Sazed", connected = true),
    BARTIMAEUS("Bartimaeus", connected = false),
}
