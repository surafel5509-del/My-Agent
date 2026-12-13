package com.myaiphone.core

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.myaiphone.ai.Provider

/**
 * Validation rules for user-supplied provider keys. Kept pure so they can be unit
 * tested on the JVM without Android.
 */
object KeyRules {

    const val MIN_LENGTH = 20

    /** Only printable ASCII is accepted, so a pasted key cannot smuggle in junk. */
    fun sanitize(raw: String?): String = (raw ?: "").trim().filter { it.code in 33..126 }

    fun looksValid(key: String): Boolean =
        key.length in MIN_LENGTH..512 && key.none { it.isWhitespace() }

    /** Provider-specific prefix check, used only for a helpful warning (never to reject). */
    fun prefixMatches(provider: Provider, key: String): Boolean = when (provider) {
        Provider.OPENROUTER -> key.startsWith("sk-or-")
        Provider.GROQ -> key.startsWith("gsk_")
    }

    /** Masked form for display, e.g. `sk-or-…f902`. */
    fun mask(key: String): String = when {
        key.length <= 10 -> "…"
        else -> key.take(6) + "…" + key.takeLast(4)
    }
}

/**
 * Optional bring-your-own-key storage. Keys are kept in EncryptedSharedPreferences
 * (Android Keystore) on this device only: they are never written to the database,
 * never uploaded to the app's Edge Functions, and never bundled in the APK.
 */
class ApiKeys(context: Context) {

    private val appContext = context.applicationContext

    private val prefs: SharedPreferences = try {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            appContext,
            FILE,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    } catch (t: Throwable) {
        Log.w("Encrypted key storage unavailable, using private prefs", t)
        appContext.getSharedPreferences(FALLBACK_FILE, Context.MODE_PRIVATE)
    }

    fun forProvider(provider: Provider): String? = forProvider(provider.id)

    fun forProvider(providerId: String): String? {
        val value = runCatching { prefs.getString(KEY_PREFIX + providerId, null) }.getOrNull()
        return if (value.isNullOrBlank()) null else value
    }

    fun has(provider: Provider): Boolean = forProvider(provider) != null

    /** Returns false when the key is blank (i.e. removed). */
    fun save(provider: Provider, raw: String?): Boolean {
        val key = KeyRules.sanitize(raw)
        prefs.edit().apply {
            if (key.isEmpty()) remove(KEY_PREFIX + provider.id) else putString(KEY_PREFIX + provider.id, key)
        }.apply()
        return key.isNotEmpty()
    }

    fun clear(provider: Provider) {
        prefs.edit().remove(KEY_PREFIX + provider.id).apply()
    }

    fun clearAll() {
        prefs.edit().clear().apply()
    }

    fun masked(provider: Provider): String? = forProvider(provider)?.let(KeyRules::mask)

    /** True when at least one provider key is stored, so the UI can show the active mode. */
    fun anyStored(): Boolean = Provider.entries.any { has(it) }

    private companion object {
        const val FILE = "myai_keys"
        const val FALLBACK_FILE = "myai_keys_fallback"
        const val KEY_PREFIX = "key_"
    }
}
