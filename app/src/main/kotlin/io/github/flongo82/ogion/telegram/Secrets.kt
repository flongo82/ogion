package io.github.flongo82.ogion.telegram

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The personal Telegram keys (`api_id` and `api_hash`, from my.telegram.org) and the key that
 * encrypts the TDLib database, where the account sign-in lives. They are in the app's private
 * storage, excluded from backups, encrypted with an Android Keystore key that never leaves
 * the phone. They are neither in the repository nor in the APK: they are entered in the app.
 *
 * Two non-secret things live here too: since when voice notes are sent on their own, and
 * sazed's bot chat once verified.
 */
internal class Secrets(context: Context) {
    data class Keys(val apiId: Int, val apiHash: String)

    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun keys(): Keys? {
        val id = prefs.getInt(API_ID, 0).takeIf { it > 0 } ?: return null
        val hash = prefs.getString(API_HASH, null)?.let(::decrypt) ?: return null
        return Keys(id, hash.toString(Charsets.UTF_8))
    }

    fun saveKeys(keys: Keys) = prefs.edit {
        putInt(API_ID, keys.apiId)
        putString(API_HASH, encrypt(keys.apiHash.toByteArray(Charsets.UTF_8)))
    }

    fun forgetKeys() = prefs.edit {
        remove(API_ID)
        remove(API_HASH)
    }

    /**
     * The TDLib database key: 32 random bytes, created the first time. [fresh] is true if the
     * key is new: then an old database, if any, can no longer be opened and must be rebuilt.
     */
    fun databaseKey(): DatabaseKey {
        prefs.getString(DB_KEY, null)?.let(::decrypt)?.let { return DatabaseKey(it, fresh = false) }
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        prefs.edit { putString(DB_KEY, encrypt(key)) }
        return DatabaseKey(key, fresh = true)
    }

    class DatabaseKey(val bytes: ByteArray, val fresh: Boolean)

    /** Since when voice notes go out on their own: those recorded earlier are only sent by hand. */
    var sendFrom: Long
        get() = prefs.getLong(SEND_FROM, 0L)
        set(value) = prefs.edit { putLong(SEND_FROM, value) }

    /** The chat of sazed's bot, once verified; 0 if not found yet. */
    var sazedChatId: Long
        get() = prefs.getLong(SAZED_CHAT, 0L)
        set(value) = prefs.edit { putLong(SAZED_CHAT, value) }

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private fun encrypt(data: ByteArray): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        return Base64.encodeToString(cipher.iv + cipher.doFinal(data), Base64.NO_WRAP)
    }

    /** Null if decryption fails (for example if the Keystore has lost the key). */
    private fun decrypt(text: String): ByteArray? = runCatching {
        val bytes = Base64.decode(text, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, bytes, 0, IV_BYTES))
        cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES)
    }.getOrNull()

    private companion object {
        const val FILE = "telegram"
        const val API_ID = "api_id"
        const val API_HASH = "api_hash"
        const val DB_KEY = "database_key"
        const val SEND_FROM = "send_from"
        const val SAZED_CHAT = "sazed_chat"
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "ogion-telegram"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}
