package io.github.flongo82.ogion.link

import io.github.flongo82.ogion.BuildConfig
import io.github.flongo82.ogion.agents.Agent

/** How to reach each agent. */
object Links {
    /**
     * Home Assistant, from secrets/home-assistant.properties (pinned in the app by the build);
     * null if the address or token is missing.
     */
    val homeAssistant: AssistConfig? =
        if (BuildConfig.HA_URL.isNotEmpty() && BuildConfig.HA_TOKEN.isNotEmpty()) {
            AssistConfig(BuildConfig.HA_URL, BuildConfig.HA_TOKEN, BuildConfig.HA_PIPELINE)
        } else {
            null
        }

    /** The language of the agents' replies, which the phone reads with its text-to-speech. */
    const val REPLY_LANGUAGE = BuildConfig.HA_LANGUAGE

    private val assist: AgentLink? by lazy { homeAssistant?.let { AssistLink(it) } }

    /**
     * The adapter for [agent], or null if Ogion does not reach it this way. Sazed goes through
     * Telegram voice notes for now (see [io.github.flongo82.ogion.telegram.Delivery]).
     */
    fun forAgent(agent: Agent): AgentLink? = when (agent) {
        Agent.BARTIMAEUS -> assist
        Agent.SAZED -> null
    }
}
