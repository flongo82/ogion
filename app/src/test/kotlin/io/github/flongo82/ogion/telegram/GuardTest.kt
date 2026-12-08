package io.github.flongo82.ogion.telegram

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardTest {
    /** A test ID instead of the real one, which lives outside git (secrets/sazed-bot.properties). */
    private val sazed = 4_242_424_242L
    private val voice = TdApi.InputMessageVoiceNote().apply {
        voiceNote = TdApi.InputVoiceNote(TdApi.InputFileLocal("/voice-note.ogg"), 3, null)
    }

    private fun message(chatId: Long, content: TdApi.InputMessageContent = voice) =
        TdApi.SendMessage().apply {
            this.chatId = chatId
            inputMessageContent = content
        }

    private fun allowed(query: TdApi.Function<*>, verifiedChatId: Long) = Guard.allowed(query, verifiedChatId, sazed)

    @Test
    fun `login and the bot search pass`() {
        assertTrue(allowed(TdApi.CheckAuthenticationCode("12345"), 0L))
        assertTrue(allowed(TdApi.SearchPublicChat("test_bot"), 0L))
        assertTrue(allowed(TdApi.GetMe(), 0L))
    }

    @Test
    fun `until the chat is verified nothing goes out`() {
        assertFalse(allowed(message(sazed), 0L))
    }

    @Test
    fun `a voice note in the verified chat passes`() {
        assertTrue(allowed(message(sazed), sazed))
    }

    @Test
    fun `without a pinned ID nothing goes out, not even in the verified chat`() {
        assertFalse(Guard.allowed(message(sazed), sazed, pinnedId = 0L))
    }

    @Test
    fun `no message to other chats, not even a voice note`() {
        assertFalse(allowed(message(sazed + 1), sazed))
        assertFalse(allowed(message(777L), 777L))
    }

    @Test
    fun `in the bot chat only voice notes, no texts`() {
        val text = TdApi.InputMessageText().apply { this.text = TdApi.FormattedText("ciao", emptyArray()) }
        assertFalse(allowed(message(sazed, text), sazed))
    }

    @Test
    fun `no forwards, deletions or reads of other chats`() {
        assertFalse(allowed(TdApi.ForwardMessages().apply { chatId = sazed }, sazed))
        assertFalse(allowed(TdApi.DeleteMessages(sazed, longArrayOf(1), true), sazed))
        assertFalse(allowed(TdApi.GetChats(null, 100), sazed))
        assertFalse(allowed(TdApi.GetChatHistory(sazed, 0, 0, 10, false), sazed))
        assertFalse(allowed(TdApi.SendMessageAlbum().apply { chatId = sazed }, sazed))
    }
}
