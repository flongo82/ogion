package io.github.flongo82.ogion.telegram

import org.drinkless.tdlib.TdApi

/**
 * The fixed constraint on requests to Telegram: Ogion can sign in to the account, find and check
 * sazed's bot and send it a voice note. Nothing else: no messages to other chats, no texts,
 * forwards, deletions or reads of other conversations.
 */
internal object Guard {
    /**
     * [verifiedChatId]: the bot's chat, already verified; 0 if it is not yet. [pinnedId]: the
     * bot's pinned ID (0 if there is none), to be changed only in tests.
     */
    fun allowed(query: TdApi.Function<*>, verifiedChatId: Long, pinnedId: Long = SazedBot.USER_ID): Boolean = when (query) {
        is TdApi.SetTdlibParameters,
        is TdApi.SetAuthenticationPhoneNumber,
        is TdApi.CheckAuthenticationCode,
        is TdApi.CheckAuthenticationPassword,
        is TdApi.SetAuthenticationEmailAddress,
        is TdApi.CheckAuthenticationEmailCode,
        is TdApi.LogOut,
        is TdApi.Close,
        is TdApi.SetNetworkType,
        is TdApi.GetMe,
        is TdApi.SearchPublicChat,
        is TdApi.GetChat,
        is TdApi.GetUser -> true
        is TdApi.SendMessage ->
            pinnedId != 0L && verifiedChatId == pinnedId && query.chatId == verifiedChatId &&
                query.inputMessageContent is TdApi.InputMessageVoiceNote
        else -> false
    }
}
