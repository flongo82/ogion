package io.github.flongo82.ogion.telegram

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.io.File

/**
 * The link to my Telegram account, with TDLib. It handles sign-in (keys, number, code, password:
 * I enter them on the screen) and sends the voice notes to sazed's bot.
 *
 * Every request goes through [Guard] before reaching TDLib: only the sign-in ones get through,
 * those to find and check the bot, and sending a voice note in its chat after verifying its name
 * and ID ([SazedBot]). Any other request is refused before it goes out.
 */
object Telegram {
    sealed interface State {
        /** `api_id` and `api_hash` are missing. */
        data object NoKeys : State
        data object Starting : State
        data object WaitPhone : State
        /** [where]: where the code was delivered (Telegram app, SMS, call…). */
        data class WaitCode(val where: String) : State
        data class WaitPassword(val hint: String) : State
        data object WaitEmail : State
        data object WaitEmailCode : State
        /** Logged in as [name]. */
        data class Ready(val name: String) : State
        /** Telegram asks for a step Ogion cannot do (sign-up, purchases…). */
        data class Unsupported(val what: String) : State
        data object Closing : State
    }

    /** How far the search for sazed's bot chat has got. */
    sealed interface Sazed {
        data object Unknown : Sazed
        /** Found and verified: voice notes can go out. */
        data class Verified(val userId: Long) : Sazed
        /** Found by name, but the ID is not in secrets/sazed-bot.properties yet: no sending. */
        data class NotPinned(val userId: Long) : Sazed
        /** The name leads to another ID, or to something that is not a bot: no sending. */
        data class Mismatch(val userId: Long) : Sazed
        data class NotFound(val reason: String) : Sazed
        /** No bot in secrets/sazed-bot.properties: the app looks for nothing and sends nothing. */
        data object NotConfigured : Sazed
    }

    private val _state = MutableStateFlow<State>(State.NoKeys)
    val state: StateFlow<State> = _state.asStateFlow()
    private val _sazed = MutableStateFlow<Sazed>(Sazed.Unknown)
    val sazed: StateFlow<Sazed> = _sazed.asStateFlow()
    /** The last error to show on the screen, already in plain English when I know it. */
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private lateinit var app: Context
    private lateinit var secrets: Secrets
    @Volatile private var client: Client? = null
    /** To do once TDLib has fully closed (for example: changing the keys). */
    @Volatile private var afterClose: (() -> Unit)? = null
    /** The bot's chat, only after verification: the only one [allowed] lets us write in. */
    @Volatile private var verifiedChatId = 0L
    /** The sends in progress, by temporary message ID. */
    private val sending = java.util.concurrent.ConcurrentHashMap<Long, (Result<Unit>) -> Unit>()

    val canSend: Boolean
        get() = _state.value is State.Ready && verifiedChatId != 0L

    /**
     * Since when voice notes go out on their own: from the first time the bot was found and
     * verified (0 until then). Hours can pass between the first sign-in and the ID being
     * pinned in the code: the voice notes recorded in the meantime do not all go out
     * together, they are sent by hand.
     */
    val sendFrom: Long
        get() = if (::secrets.isInitialized) secrets.sendFrom else 0L

    /** Starts TDLib, if the keys are there. Can be called more than once. */
    @Synchronized
    fun start(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        secrets = Secrets(app)
        Client.execute(TdApi.SetLogVerbosityLevel(1))
        watchNetwork()
        if (secrets.keys() != null) createClient() else _state.value = State.NoKeys
    }

    fun saveKeys(apiId: Int, apiHash: String) {
        secrets.saveKeys(Secrets.Keys(apiId, apiHash.trim()))
        _error.value = null
        if (client == null) createClient()
    }

    /** Forgets the keys and rebuilds the TDLib database from scratch (to fix wrong keys). */
    fun changeKeys() {
        _error.value = null
        closeThen {
            secrets.forgetKeys()
            dir().deleteRecursively()
            _state.value = State.NoKeys
        }
    }

    fun submitPhone(phone: String) = authorize(TdApi.SetAuthenticationPhoneNumber(phone.trim(), null))
    fun submitCode(code: String) = authorize(TdApi.CheckAuthenticationCode(code.trim()))
    fun submitPassword(password: String) = authorize(TdApi.CheckAuthenticationPassword(password))
    fun submitEmail(email: String) = authorize(TdApi.SetAuthenticationEmailAddress(email.trim()))
    fun submitEmailCode(code: String) =
        authorize(TdApi.CheckAuthenticationEmailCode(TdApi.EmailAddressAuthenticationCode(code.trim())))

    fun logOut() {
        _error.value = null
        send(TdApi.LogOut()) { }
    }

    /**
     * Sends a voice note to sazed's bot. [done] comes when Telegram has confirmed (or refused)
     * the sending: without network TDLib waits and retries by itself.
     */
    fun sendVoiceNote(file: File, durationMs: Long, done: (Result<Unit>) -> Unit) {
        val chatId = verifiedChatId
        if (_state.value !is State.Ready || chatId == 0L) {
            done(Result.failure(IllegalStateException("Telegram is not connected")))
            return
        }
        val seconds = ((durationMs + 500) / 1000).toInt().coerceAtLeast(1)
        val content = TdApi.InputMessageVoiceNote().apply {
            voiceNote = TdApi.InputVoiceNote(TdApi.InputFileLocal(file.absolutePath), seconds, null)
        }
        val message = TdApi.SendMessage().apply {
            this.chatId = chatId
            inputMessageContent = content
        }
        send(message) { result ->
            when (result) {
                is TdApi.Message -> sending[result.id] = done
                is TdApi.Error -> done(Result.failure(IllegalStateException(describe(result))))
                else -> done(Result.failure(IllegalStateException("Unexpected response from Telegram")))
            }
        }
    }

    private fun allowed(query: TdApi.Function<*>) = Guard.allowed(query, verifiedChatId)

    private fun send(query: TdApi.Function<*>, handler: (TdApi.Object) -> Unit) {
        val current = client
        if (current == null) {
            handler(TdApi.Error(500, "Telegram is not started"))
            return
        }
        if (!allowed(query)) {
            Log.e(TAG, "Request to Telegram refused: ${query.javaClass.simpleName}")
            handler(TdApi.Error(403, "Request not allowed"))
            return
        }
        current.send(query) { result -> handler(result) }
    }

    private fun authorize(query: TdApi.Function<*>) {
        _error.value = null
        send(query) { result -> if (result is TdApi.Error) _error.value = describe(result) }
    }

    private fun createClient() {
        _state.value = State.Starting
        client = Client.create(::onUpdate, { e -> Log.e(TAG, "Error in a Telegram update", e) }, { e ->
            Log.e(TAG, "Telegram error", e)
        })
    }

    private fun closeThen(action: () -> Unit) {
        if (client == null) {
            action()
            return
        }
        afterClose = action
        _state.value = State.Closing
        send(TdApi.Close()) { }
    }

    private fun onUpdate(update: TdApi.Object) {
        when (update) {
            is TdApi.UpdateAuthorizationState -> onAuthorization(update.authorizationState)
            is TdApi.UpdateMessageSendSucceeded -> sending.remove(update.oldMessageId)?.invoke(Result.success(Unit))
            is TdApi.UpdateMessageSendFailed ->
                sending.remove(update.oldMessageId)?.invoke(Result.failure(IllegalStateException(describe(update.error))))
            else -> Unit
        }
    }

    private fun onAuthorization(state: TdApi.AuthorizationState) {
        when (state) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> sendParameters()
            is TdApi.AuthorizationStateWaitPhoneNumber -> _state.value = State.WaitPhone
            is TdApi.AuthorizationStateWaitCode -> _state.value = State.WaitCode(codeWhere(state.codeInfo.type))
            is TdApi.AuthorizationStateWaitPassword -> _state.value = State.WaitPassword(state.passwordHint.orEmpty())
            is TdApi.AuthorizationStateWaitEmailAddress -> _state.value = State.WaitEmail
            is TdApi.AuthorizationStateWaitEmailCode -> _state.value = State.WaitEmailCode
            is TdApi.AuthorizationStateWaitRegistration ->
                _state.value = State.Unsupported("this number has no Telegram account")
            is TdApi.AuthorizationStateWaitPremiumPurchase ->
                _state.value = State.Unsupported("Telegram requires Premium to sign in")
            is TdApi.AuthorizationStateWaitOtherDeviceConfirmation ->
                _state.value = State.Unsupported("confirmation from another device")
            is TdApi.AuthorizationStateReady -> onReady()
            is TdApi.AuthorizationStateLoggingOut -> _state.value = State.Closing
            is TdApi.AuthorizationStateClosing -> _state.value = State.Closing
            is TdApi.AuthorizationStateClosed -> onClosed()
            else -> _state.value = State.Unsupported(state.javaClass.simpleName)
        }
    }

    private fun sendParameters() {
        val keys = secrets.keys()
        if (keys == null) {
            _state.value = State.NoKeys
            return
        }
        val key = secrets.databaseKey()
        if (key.fresh) dir().deleteRecursively()
        val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull()
        val parameters = TdApi.SetTdlibParameters().apply {
            useTestDc = false
            databaseDirectory = File(dir(), "database").absolutePath
            filesDirectory = File(dir(), "file").absolutePath
            databaseEncryptionKey = key.bytes
            useFileDatabase = true
            useChatInfoDatabase = true
            useMessageDatabase = false
            useSecretChats = false
            apiId = keys.apiId
            apiHash = keys.apiHash
            systemLanguageCode = "it"
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}"
            systemVersion = "Android ${Build.VERSION.RELEASE}"
            applicationVersion = "Ogion ${version.orEmpty()}"
        }
        send(parameters) { result ->
            if (result is TdApi.Error) {
                Log.e(TAG, "TDLib parameters rejected: ${result.message}")
                _error.value = describe(result)
            }
        }
    }

    private fun onReady() {
        _state.value = State.Ready("")
        send(TdApi.GetMe()) { me ->
            if (me is TdApi.User && _state.value is State.Ready) {
                _state.value = State.Ready(listOf(me.firstName, me.lastName).filter { it.isNotBlank() }.joinToString(" "))
            }
        }
        findSazed()
    }

    private fun onClosed() {
        client = null
        verifiedChatId = 0L
        _sazed.value = Sazed.Unknown
        sending.values.forEach { it(Result.failure(IllegalStateException("Telegram has closed"))) }
        sending.clear()
        val action = afterClose
        afterClose = null
        action?.invoke()
        // After signing out of the account it starts over, ready for a new sign-in.
        if (secrets.keys() != null) createClient() else _state.value = State.NoKeys
    }

    /**
     * Finds the bot's chat by name and checks that it really is the one: a bot, with that
     * name and with the ID pinned in [SazedBot]. Only then can the voice notes go out.
     */
    private fun findSazed() {
        if (SazedBot.USERNAME.isEmpty()) {
            _sazed.value = Sazed.NotConfigured
            return
        }
        send(TdApi.SearchPublicChat(SazedBot.USERNAME)) { chat ->
            when {
                chat is TdApi.Chat && chat.type is TdApi.ChatTypePrivate ->
                    checkSazed(chat.id, (chat.type as TdApi.ChatTypePrivate).userId)
                chat is TdApi.Error -> {
                    // Offline the search fails: for a chat already verified, the database is enough.
                    val known = secrets.sazedChatId
                    if (known != 0L) recheckKnown(known) else _sazed.value = Sazed.NotFound(describe(chat))
                }
                else -> _sazed.value = Sazed.NotFound("@${SazedBot.USERNAME} is not a bot")
            }
        }
    }

    private fun recheckKnown(chatId: Long) {
        send(TdApi.GetChat(chatId)) { chat ->
            val type = (chat as? TdApi.Chat)?.type
            if (type is TdApi.ChatTypePrivate) checkSazed(chatId, type.userId)
            else _sazed.value = Sazed.NotFound(if (chat is TdApi.Error) describe(chat) else "chat not found")
        }
    }

    private fun checkSazed(chatId: Long, userId: Long) {
        send(TdApi.GetUser(userId)) { user ->
            val isBot = user is TdApi.User && user.type is TdApi.UserTypeBot
            val names = (user as? TdApi.User)?.usernames?.activeUsernames.orEmpty()
            _sazed.value = when {
                !isBot || names.none { it.equals(SazedBot.USERNAME, ignoreCase = true) } -> Sazed.Mismatch(userId)
                SazedBot.USER_ID == 0L -> Sazed.NotPinned(userId)
                userId != SazedBot.USER_ID || chatId != SazedBot.USER_ID -> Sazed.Mismatch(userId)
                else -> {
                    verifiedChatId = chatId
                    secrets.sazedChatId = chatId
                    if (secrets.sendFrom == 0L) secrets.sendFrom = System.currentTimeMillis()
                    Sazed.Verified(userId)
                }
            }
            Log.i(TAG, "sazed's bot: ${_sazed.value}")
            if (_sazed.value is Sazed.Verified) Delivery.sendPending(app)
        }
    }

    /** Tells TDLib when the network is there and when it is gone, so it reconnects at once. */
    private fun watchNetwork() {
        val connectivity = app.getSystemService(ConnectivityManager::class.java) ?: return
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                val type = when {
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> TdApi.NetworkTypeWiFi()
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> TdApi.NetworkTypeMobile()
                    else -> TdApi.NetworkTypeOther()
                }
                if (client != null) send(TdApi.SetNetworkType(type)) { }
            }

            override fun onLost(network: Network) {
                // From Wi-Fi to mobile data, the new network can come before the old one is lost.
                if (connectivity.activeNetwork != null) return
                if (client != null) send(TdApi.SetNetworkType(TdApi.NetworkTypeNone())) { }
            }
        })
    }

    private fun codeWhere(type: TdApi.AuthenticationCodeType): String = when (type) {
        is TdApi.AuthenticationCodeTypeTelegramMessage -> "nell'app Telegram"
        is TdApi.AuthenticationCodeTypeSms -> "by SMS"
        is TdApi.AuthenticationCodeTypeCall -> "by a call"
        else -> "on the phone"
    }

    /** The most common sign-in errors, in plain English; the others as Telegram sends them. */
    private fun describe(error: TdApi.Error): String {
        val message = error.message.orEmpty()
        return when {
            "API_ID_INVALID" in message || "api_id" in message.lowercase() ->
                "invalid api_id or api_hash: check them on my.telegram.org"
            "PHONE_NUMBER_INVALID" in message -> "invalid number: write it with the country code, for example +39…"
            "PHONE_CODE_INVALID" in message -> "wrong code"
            "PHONE_CODE_EXPIRED" in message -> "code expired: enter the number again to get another one"
            "PASSWORD_HASH_INVALID" in message -> "wrong password"
            "EMAIL_CODE_INVALID" in message -> "wrong email code"
            "FLOOD_WAIT" in message || error.code == 429 -> "too many attempts: try again later"
            "USERNAME_NOT_OCCUPIED" in message || "USERNAME_INVALID" in message ->
                "@${SazedBot.USERNAME} does not exist"
            else -> message.ifEmpty { "error ${error.code}" }
        }
    }

    private fun dir() = File(app.filesDir, "telegram")

    private const val TAG = "Ogion"
}
