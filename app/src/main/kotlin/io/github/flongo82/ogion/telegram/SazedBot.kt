package io.github.flongo82.ogion.telegram

import io.github.flongo82.ogion.BuildConfig

/**
 * The only chat Ogion can write in: that of sazed's bot. Name and numeric ID are in
 * secrets/sazed-bot.properties, outside git, and the build pins them in the app: the app checks
 * both before sending anything, and refuses any other chat (see [Telegram] and [Guard]).
 */
object SazedBot {
    /** The bot's name, without @. Empty if the file is missing: then the app looks for no bot. */
    const val USERNAME = BuildConfig.SAZED_BOT_USERNAME

    /**
     * The bot's numeric ID. If the name led to another ID, the app would send nothing. With 0 the
     * app finds the bot by name, shows its ID on the screen and sends nothing.
     */
    const val USER_ID = BuildConfig.SAZED_BOT_ID
}
