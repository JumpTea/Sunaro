// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.store

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayOutputStream
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** One authenticated envelope per record. A file cannot be moved to another conversation. */
internal class HistoryCipher(load: () -> SecretKey) {
    private val key by lazy(load)

    fun seal(name: String, plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(ALGORITHM)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == NONCE_SIZE)
        cipher.updateAAD(encodeAad(name))
        return MAGIC + cipher.iv + cipher.doFinal(plain)
    }

    fun open(name: String, bytes: ByteArray): ByteArray {
        val offset = MAGIC.size + NONCE_SIZE
        require(bytes.size >= offset + 16 && bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC))
        val cipher = Cipher.getInstance(ALGORITHM)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, MAGIC.size, NONCE_SIZE))
        cipher.updateAAD(encodeAad(name))
        return cipher.doFinal(bytes, offset, bytes.size - offset)
    }

    // Standard UTF-8 for well-formed names (keeps existing envelopes compatible); unpaired
    // surrogates use a CESU-8 style 3-byte sequence so distinct names cannot collide.
    private fun encodeAad(name: String): ByteArray {
        var i = 0
        while (i < name.length) {
            val c = name[i]
            if (Character.isHighSurrogate(c)) {
                if (i + 1 < name.length && Character.isLowSurrogate(name[i + 1])) {
                    i += 2
                } else {
                    return encodeAadLossless(name)
                }
            } else if (Character.isLowSurrogate(c)) {
                return encodeAadLossless(name)
            } else {
                i++
            }
        }
        return name.toByteArray(Charsets.UTF_8)
    }

    private fun encodeAadLossless(name: String): ByteArray {
        val out = ByteArrayOutputStream(name.length + 8)
        var i = 0
        while (i < name.length) {
            val c = name[i]
            if (Character.isHighSurrogate(c) && i + 1 < name.length && Character.isLowSurrogate(name[i + 1])) {
                val cp = Character.toCodePoint(c, name[i + 1])
                out.write(0xF0 or (cp ushr 18))
                out.write(0x80 or ((cp ushr 12) and 0x3F))
                out.write(0x80 or ((cp ushr 6) and 0x3F))
                out.write(0x80 or (cp and 0x3F))
                i += 2
            } else if (Character.isHighSurrogate(c) || Character.isLowSurrogate(c)) {
                val v = c.code
                out.write(0xE0 or (v ushr 12))
                out.write(0x80 or ((v ushr 6) and 0x3F))
                out.write(0x80 or (v and 0x3F))
                i++
            } else {
                val v = c.code
                when {
                    v < 0x80 -> out.write(v)
                    v < 0x800 -> {
                        out.write(0xC0 or (v ushr 6))
                        out.write(0x80 or (v and 0x3F))
                    }
                    else -> {
                        out.write(0xE0 or (v ushr 12))
                        out.write(0x80 or ((v ushr 6) and 0x3F))
                        out.write(0x80 or (v and 0x3F))
                    }
                }
                i++
            }
        }
        return out.toByteArray()
    }

    companion object {
        private const val ALGORITHM = "AES/GCM/NoPadding"
        private const val NONCE_SIZE = 12
        private const val ALIAS = "sunaro.history.v1"
        private const val PROVIDER = "AndroidKeyStore"
        private val MAGIC = byteArrayOf(0x53, 0x4e, 0x52, 1)

        private val KEY_LOCK = Any()

        fun android() = HistoryCipher { loadAndroidKey() }

        private fun loadAndroidKey(): SecretKey {
            return synchronized(KEY_LOCK) {
                val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
                (store.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_AES, PROVIDER
                ).run {
                    init(KeyGenParameterSpec.Builder(
                        ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                    ).setKeySize(256)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build())
                    generateKey()
                }
            }
        }
    }
}
