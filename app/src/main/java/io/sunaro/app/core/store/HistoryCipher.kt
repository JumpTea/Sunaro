// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.store

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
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
        cipher.updateAAD(name.toByteArray())
        return MAGIC + cipher.iv + cipher.doFinal(plain)
    }

    fun open(name: String, bytes: ByteArray): ByteArray {
        val offset = MAGIC.size + NONCE_SIZE
        require(bytes.size >= offset + 16 && bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC))
        val cipher = Cipher.getInstance(ALGORITHM)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, MAGIC.size, NONCE_SIZE))
        cipher.updateAAD(name.toByteArray())
        return cipher.doFinal(bytes, offset, bytes.size - offset)
    }

    companion object {
        private const val ALGORITHM = "AES/GCM/NoPadding"
        private const val NONCE_SIZE = 12
        private const val ALIAS = "sunaro.history.v1"
        private const val PROVIDER = "AndroidKeyStore"
        private val MAGIC = byteArrayOf(0x53, 0x4e, 0x52, 1)

        fun android() = HistoryCipher {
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
