package com.myaiphone.data.remote

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.myaiphone.core.Log

data class Session(
    val accessToken: String,
    val refreshToken: String,
    val expiresAtEpochSeconds: Long,
    val userId: String,
    val email: String,
    val displayName: String?
) {
    fun isExpired(skewSeconds: Long = 60): Boolean =
        System.currentTimeMillis() / 1000 >= (expiresAtEpochSeconds - skewSeconds)
}

/**
 * Persists the Supabase session in EncryptedSharedPreferences when the device
 * keystore cooperates (it does on the vast majority of API 26+ phones), with a
 * plain-preferences fallback so the app still works on quirky OEM keystores.
 */
class SessionStore(context: Context) {

    private val prefs: SharedPreferences = try {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            ENCRYPTED_FILE,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    } catch (t: Throwable) {
        Log.w("Encrypted storage unavailable, falling back to private prefs", t)
        context.getSharedPreferences(FALLBACK_FILE, Context.MODE_PRIVATE)
    }

    fun save(session: Session) {
        prefs.edit()
            .putString(K_ACCESS, session.accessToken)
            .putString(K_REFRESH, session.refreshToken)
            .putLong(K_EXP, session.expiresAtEpochSeconds)
            .putString(K_USER, session.userId)
            .putString(K_EMAIL, session.email)
            .putString(K_NAME, session.displayName)
            .apply()
    }

    fun load(): Session? {
        val access = prefs.getString(K_ACCESS, null) ?: return null
        val refresh = prefs.getString(K_REFRESH, null) ?: return null
        val userId = prefs.getString(K_USER, null) ?: return null
        return Session(
            accessToken = access,
            refreshToken = refresh,
            expiresAtEpochSeconds = prefs.getLong(K_EXP, 0L),
            userId = userId,
            email = prefs.getString(K_EMAIL, "") ?: "",
            displayName = prefs.getString(K_NAME, null)
        )
    }

    fun updateTokens(accessToken: String, refreshToken: String, expiresAt: Long) {
        prefs.edit()
            .putString(K_ACCESS, accessToken)
            .putString(K_REFRESH, refreshToken)
            .putLong(K_EXP, expiresAt)
            .apply()
    }

    fun updateProfile(email: String, displayName: String?) {
        prefs.edit().putString(K_EMAIL, email).putString(K_NAME, displayName).apply()
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    private companion object {
        const val ENCRYPTED_FILE = "myai_session"
        const val FALLBACK_FILE = "myai_session_plain"
        const val K_ACCESS = "access_token"
        const val K_REFRESH = "refresh_token"
        const val K_EXP = "expires_at"
        const val K_USER = "user_id"
        const val K_EMAIL = "email"
        const val K_NAME = "name"
    }
}
