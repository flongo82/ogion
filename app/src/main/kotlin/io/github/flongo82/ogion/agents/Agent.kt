package io.github.flongo82.ogion.agents

import io.github.flongo82.ogion.link.Links

/**
 * The agents Ogion can call. [connected]: whether Ogion can reach it. Sazed through Telegram
 * voice notes; Bartimaeus through Home Assistant, if secrets/home-assistant.properties exists
 * (see [Links]).
 */
enum class Agent(val displayName: String, val connected: Boolean) {
    SAZED("Sazed", connected = true),
    BARTIMAEUS("Bartimaeus", connected = Links.homeAssistant != null),
}
