package io.github.flongo82.ogion.telegram

/**
 * The only chat Ogion can write in: that of sazed's bot. Name and numeric ID are pinned here;
 * the app checks both before sending anything, and refuses any other chat (see [Telegram]).
 */
object SazedBot {
    const val USERNAME = "nome_del_bot"

    /**
     * The bot's numeric ID, read by the app at the first sign-in (2026-12-08). If the name
     * led to another ID, the app would send nothing. With 0 the app finds the bot by name,
     * shows its ID on the screen and sends nothing.
     */
    const val USER_ID = 0L
}
