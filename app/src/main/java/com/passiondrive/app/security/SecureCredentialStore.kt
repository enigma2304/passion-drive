package com.passiondrive.app.security

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.passiondrive.app.core.contract.CredentialStore
import java.security.KeyStore

/**
 * Hardware-backed encrypted credential store for Passion Drive's Gemini API key.
 *
 * Uses [EncryptedSharedPreferences] backed by an Android Keystore [MasterKey]
 * (`AES256_GCM` master key, `AES256_SIV` key encryption, `AES256_GCM` value encryption).
 *
 * Resilience & hygiene guarantees:
 * - Recovers cleanly if the Android Keystore keyset becomes corrupted or invalidated
 *   (e.g., after OS upgrade or device restore) instead of crashing the app.
 * - Never writes plaintext keys to disk; if encrypted storage is completely unavailable,
 *   falls back only to volatile in-memory storage for the current process lifetime.
 * - Never logs raw API keys under any code path.
 */
class SecureCredentialStore(context: Context) : CredentialStore {

    private val appContext: Context = context.applicationContext
    private val lock = Any()

    @Volatile
    private var encryptedPrefs: SharedPreferences? = null

    @Volatile
    private var useVolatileFallback: Boolean = false

    @Volatile
    private var volatileApiKey: String? = null

    override fun getApiKey(): String? {
        synchronized(lock) {
            if (useVolatileFallback) {
                return volatileApiKey?.trim()?.takeIf { it.isNotEmpty() }
            }

            val prefs = getOrCreateEncryptedPrefs()
                ?: return volatileApiKey?.trim()?.takeIf { it.isNotEmpty() }
            return try {
                prefs.getString(KEY_GEMINI_API_KEY, null)?.trim()?.takeIf { it.isNotEmpty() }
            } catch (e: Exception) {
                Log.w(TAG, "Encrypted credential read failed (${e.javaClass.simpleName}); resetting store.")
                recoverCorruptedStore()
                null
            }
        }
    }

    override fun saveApiKey(apiKey: String) {
        synchronized(lock) {
            val trimmed = apiKey.trim()
            if (trimmed.isEmpty()) {
                clearApiKeyLocked()
                return
            }

            if (useVolatileFallback) {
                volatileApiKey = trimmed
                return
            }

            val prefs = getOrCreateEncryptedPrefs()
            if (prefs == null) {
                volatileApiKey = trimmed
                return
            }

            try {
                prefs.edit().putString(KEY_GEMINI_API_KEY, trimmed).apply()
                volatileApiKey = null
            } catch (e: Exception) {
                Log.w(TAG, "Encrypted credential write failed (${e.javaClass.simpleName}); recovering store.")
                val recovered = recoverCorruptedStore()
                if (recovered != null) {
                    try {
                        recovered.edit().putString(KEY_GEMINI_API_KEY, trimmed).apply()
                        volatileApiKey = null
                        return
                    } catch (retryError: Exception) {
                        Log.w(
                            TAG,
                            "Retry write failed (${retryError.javaClass.simpleName}); using volatile memory fallback."
                        )
                    }
                }
                useVolatileFallback = true
                volatileApiKey = trimmed
            }
        }
    }

    override fun clearApiKey() {
        synchronized(lock) {
            clearApiKeyLocked()
        }
    }

    override fun hasApiKey(): Boolean = !getApiKey().isNullOrBlank()

    /**
     * Formats an API key for safe display in settings UI (e.g., `AIza••••••9xQ`).
     */
    fun maskApiKey(key: String?): String = Companion.maskApiKey(key)

    /**
     * Returns the currently stored API key masked for UI display, or `null` if no key is stored.
     */
    fun getMaskedApiKey(): String? = getApiKey()?.let { Companion.maskApiKey(it) }

    private fun clearApiKeyLocked() {
        volatileApiKey = null
        val prefs = encryptedPrefs ?: if (!useVolatileFallback) getOrCreateEncryptedPrefs() else null
        if (prefs != null) {
            runCatching {
                prefs.edit().remove(KEY_GEMINI_API_KEY).apply()
            }.onFailure { e ->
                Log.w(TAG, "Failed clearing encrypted credential (${e.javaClass.simpleName}); resetting store.")
                recoverCorruptedStore()
            }
        }
    }

    private fun getOrCreateEncryptedPrefs(): SharedPreferences? {
        encryptedPrefs?.let { return it }
        if (useVolatileFallback) return null

        return try {
            createEncryptedPrefs().also { encryptedPrefs = it }
        } catch (e: Exception) {
            Log.w(
                TAG,
                "Failed to open EncryptedSharedPreferences (${e.javaClass.simpleName}); attempting clean recovery."
            )
            recoverCorruptedStore()
        }
    }

    private fun recoverCorruptedStore(): SharedPreferences? {
        encryptedPrefs = null
        purgeCorruptedPrefsAndKeyset()

        return try {
            createEncryptedPrefs().also {
                encryptedPrefs = it
                useVolatileFallback = false
            }
        } catch (retryError: Exception) {
            Log.w(
                TAG,
                "Keystore recovery unavailable (${retryError.javaClass.simpleName}); falling back to volatile in-memory storage."
            )
            useVolatileFallback = true
            null
        }
    }

    private fun createEncryptedPrefs(): SharedPreferences {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()

        return EncryptedSharedPreferences.create(
            appContext,
            PREFS_FILE_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    private fun purgeCorruptedPrefsAndKeyset() {
        runCatching {
            appContext.deleteSharedPreferences(PREFS_FILE_NAME)
        }
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER)
            keyStore.load(null)
            if (keyStore.containsAlias(MasterKey.DEFAULT_MASTER_KEY_ALIAS)) {
                keyStore.deleteEntry(MasterKey.DEFAULT_MASTER_KEY_ALIAS)
            }
        }
    }

    companion object {
        private const val TAG = "SecureCredentialStore"
        private const val PREFS_FILE_NAME = "passion_drive_secure_credentials"
        private const val KEY_GEMINI_API_KEY = "gemini_api_key"
        private const val ANDROID_KEYSTORE_PROVIDER = "AndroidKeyStore"

        /**
         * Masks an API key for safe display in UI (e.g., `AIza••••••9xQ`).
         */
        fun maskApiKey(key: String?): String = LogRedactor.maskApiKey(key)

        /**
         * Redacts API key query parameters from URLs prior to logging.
         */
        fun redactUrl(url: String): String = LogRedactor.redactUrl(url)
    }
}
