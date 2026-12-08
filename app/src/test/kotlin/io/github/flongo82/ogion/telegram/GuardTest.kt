package io.github.flongo82.ogion.telegram

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardTest {
    private val sazed = SazedBot.USER_ID
    private val voice = TdApi.InputMessageVoiceNote().apply {
        voiceNote = TdApi.InputVoiceNote(TdApi.InputFileLocal("/voice-note.ogg"), 3, null)
    }

    private fun message(chatId: Long, content: TdApi.InputMessageContent = voice) =
        TdApi.SendMessage().apply {
            this.chatId = chatId
            inputMessageContent = content
        }

    @Test
    fun `login and the bot search pass`() {
        assertTrue(Guard.allowed(TdApi.CheckAuthenticationCode("12345"), 0L))
        assertTrue(Guard.allowed(TdApi.SearchPublicChat(SazedBot.USERNAME), 0L))
        assertTrue(Guard.allowed(TdApi.GetMe(), 0L))
    }

    @Test
    fun `until the chat is verified nothing goes out`() {
        assertFalse(Guard.allowed(message(sazed), 0L))
    }

    @Test
    fun `a voice note in the verified chat passes, if the ID is pinned`() {
        assertTrue(Guard.allowed(message(sazed), sazed) == (sazed != 0L))
    }

    @Test
    fun `the bot ID is pinned`() {
        assertTrue(SazedBot.USER_ID > 0L)
        assertTrue(Guard.allowed(message(SazedBot.USER_ID), SazedBot.USER_ID))
    }

    @Test
    fun `no message to other chats, not even a voice note`() {
        assertFalse(Guard.allowed(message(sazed + 1), sazed))
        assertFalse(Guard.allowed(message(777L), 777L))
    }

    @Test
    fun `in the bot chat only voice notes, no texts`() {
        val text = TdApi.InputMessageText().apply { this.text = TdApi.FormattedText("ciao", emptyArray()) }
        assertFalse(Guard.allowed(message(sazed, text), sazed))
    }

    @Test
    fun `no forwards, deletions or reads of other chats`() {
        assertFalse(Guard.allowed(TdApi.ForwardMessages().apply { chatId = sazed }, sazed))
        assertFalse(Guard.allowed(TdApi.DeleteMessages(sazed, longArrayOf(1), true), sazed))
        assertFalse(Guard.allowed(TdApi.GetChats(null, 100), sazed))
        assertFalse(Guard.allowed(TdApi.GetChatHistory(sazed, 0, 0, 10, false), sazed))
        assertFalse(Guard.allowed(TdApi.SendMessageAlbum().apply { chatId = sazed }, sazed))
    }
}
