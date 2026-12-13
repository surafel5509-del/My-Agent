package com.myaiphone.app.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.myaiphone.app.ai.AiProvider
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** AES-256-GCM encrypted preference values with per-provider keys held by Android Keystore. */
class SecretStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("encrypted_provider_secrets", Context.MODE_PRIVATE)
    private val keyStore: KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    @Synchronized
    fun save(provider: AiProvider, apiKey: String) {
        val normalized = apiKey.trim()
        require(normalized.isNotEmpty()) { "API key cannot be empty." }
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(alias(provider)))
            val encrypted = cipher.doFinal(normalized.toByteArray(Charsets.UTF_8))
            val payload = ByteBuffer.allocate(4 + cipher.iv.size + encrypted.size)
                .putInt(cipher.iv.size).put(cipher.iv).put(encrypted).array()
            check(prefs.edit().putString(provider.id, Base64.encodeToString(payload, Base64.NO_WRAP)).commit()) {
                "Could not save encrypted API key."
            }
        } catch (e: Exception) {
            throw SecretStoreException("Could not securely save the API key.", e)
        }
    }

    @Synchronized
    fun read(provider: AiProvider): String? {
        val encoded = prefs.getString(provider.id, null) ?: return null
        try {
            val payload = ByteBuffer.wrap(Base64.decode(encoded, Base64.NO_WRAP))
            val ivLength = payload.int
            require(ivLength in 12..16 && payload.remaining() > ivLength + 16) { "Invalid encrypted key data." }
            val iv = ByteArray(ivLength)
            payload.get(iv)
            val encrypted = ByteArray(payload.remaining())
            payload.get(encrypted)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(alias(provider)), GCMParameterSpec(128, iv))
            return String(cipher.doFinal(encrypted), Charsets.UTF_8)
        } catch (e: Exception) {
            throw SecretStoreException("The saved API key could not be decrypted. Delete it and save it again.", e)
        }
    }

    fun hasKey(provider: AiProvider): Boolean = prefs.contains(provider.id)

    @Synchronized
    fun delete(provider: AiProvider) {
        prefs.edit().remove(provider.id).commit()
        try { keyStore.deleteEntry(alias(provider)) } catch (_: Exception) { }
    }

    @Synchronized
    fun clear() {
        prefs.edit().clear().commit()
        AiProvider.values().forEach { try { keyStore.deleteEntry(alias(it)) } catch (_: Exception) { } }
    }

    private fun getOrCreateKey(alias: String): SecretKey {
        val existing = keyStore.getKey(alias, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun alias(provider: AiProvider) = "my_ai_phone_${provider.id}_aes_gcm_v1"

    class SecretStoreException(message: String, cause: Throwable) : Exception(message, cause)

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
