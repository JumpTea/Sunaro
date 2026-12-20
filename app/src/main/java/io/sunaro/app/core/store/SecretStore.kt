// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.store

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.core.content.edit
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed AES/GCM secret storage using Android Keystore.
 * API keys and other sensitive credentials must live exclusively here.
 */
class SecretStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val lock = Any()
    private val cache = HashMap<String, String?>()

    fun put(key: String, value: String) = synchronized(lock) {
        if (value.isBlank()) {
            prefs.edit { remove(key) }
            cache[key] = null
            return
        }
        val combined = runCatching { encryptWithKeystore(value) }.getOrElse {
            Log.w(TAG, "Keystore encryption failed")
            // Other slots depend on this key. A transient failure cannot authorize a reset.
            return
        }
        val encoded = Base64.encodeToString(combined, Base64.NO_WRAP)
        prefs.edit { putString(key, encoded) }
        cache[key] = value
    }

    // A failed account save must not replace the key protecting existing API configurations.
    internal fun saveAccount(slot: String, value: String): Boolean = synchronized(lock) {
        val bytes = runCatching { encryptWithKeystore(value) }.getOrNull() ?: return false
        // Keep the commit result. The KTX edit helper discards it.
        val editor = prefs.edit()
        editor.putString(slot, Base64.encodeToString(bytes, Base64.NO_WRAP))
        if (!editor.commit()) {
            prefs.edit { remove(slot) }
            return false
        }
        cache[slot] = value
        true
    }

    internal fun slots(prefix: String) = synchronized(lock) {
        prefs.all.keys.filter { it.startsWith(prefix) }
    }

    // SharedPreferences publishes in memory before commit returns. Restore the old ciphertext on failure.
    internal fun replaceSlot(slot: String, value: String?): Boolean = synchronized(lock) {
        val before = prefs.getString(slot, null)
        val encoded = value?.let {
            runCatching { Base64.encodeToString(encryptWithKeystore(it), Base64.NO_WRAP) }
                .getOrNull() ?: return false
        }
        if (!prefs.edit().putString(slot, encoded).commit()) {
            val rollback = prefs.edit().putString(slot, before)
            if (!rollback.commit()) cache.remove(slot)
            return false
        }
        cache.remove(slot)
        true
    }

    private fun encryptWithKeystore(value: String): ByteArray {
        val encryptionKey = getOrCreateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey)
        val iv = cipher.iv
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
        return combined
    }

    // A repaired slot may have changed since a previous decryption or validation failure.
    internal fun readFresh(slot: String): String? = synchronized(lock) {
        cache.remove(slot)
        get(slot)
    }

    fun get(key: String): String? = synchronized(lock) {
        if (cache.containsKey(key)) return cache[key]
        val encoded = prefs.getString(key, null) ?: run {
            cache[key] = null
            return null
        }
        val decrypted = runCatching {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size <= IV_LENGTH_BYTES) return@runCatching null
            val iv = combined.copyOfRange(0, IV_LENGTH_BYTES)
            val ciphertext = combined.copyOfRange(IV_LENGTH_BYTES, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }.getOrNull()
        if (decrypted != null) cache[key] = decrypted
        return decrypted
    }

    fun has(key: String): Boolean = !get(key).isNullOrBlank()

    /** Report durable removal to callers that must distinguish a local failure from a failed logout request. */
    @android.annotation.SuppressLint("UseKtx") // KTX edit returns Unit, but logout must check the commit result.
    internal fun removeAccount(slot: String): Boolean = synchronized(lock) {
        cache[slot] = null
        prefs.edit().remove(slot).commit()
    }

    fun remove(key: String) = synchronized(lock) {
        prefs.edit { remove(key) }
        cache[key] = null
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val TAG = "SecretStore"
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "sunaro.secret.v1"
        private const val PREFS_NAME = "sunaro_secrets"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH_BYTES = 12
        private const val TAG_BITS = 128

        const val KEY_BRAIN_API = "brain.api_key"
        const val KEY_VISION_API = "brain.vision_api_key"
        const val KEY_VOICE_ASR_API = "voice.asr_api_key"
        const val KEY_VOICE_TTS_API = "voice.tts_api_key"
        const val KEY_HA_TOKEN = "world.ha_token"
        const val KEY_WEBHOOK_TOKEN = "world.webhook_token"
        const val KEY_MQTT_PASSWORD = "world.mqtt_password"
    }
}
