package com.example.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object KeystoreManager {
    private const val TAG = "KeystoreManager"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "VlessVpnSecureKey"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_SIZE = 12
    private const val FALLBACK_PREFIX = "FALLBACK:"

    @Volatile
    private var cachedKey: SecretKey? = null

    private fun getOrCreateSecretKey(): SecretKey? {
        cachedKey?.let { return it }
        synchronized(this) {
            cachedKey?.let { return it }
            return try {
                val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE)
                keyStore.load(null)
                if (!keyStore.containsAlias(KEY_ALIAS)) {
                    val keyGenerator = KeyGenerator.getInstance(
                        KeyProperties.KEY_ALGORITHM_AES,
                        ANDROID_KEYSTORE
                    )
                    val spec = KeyGenParameterSpec.Builder(
                        KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build()
                    keyGenerator.init(spec)
                    val generated = keyGenerator.generateKey()
                    cachedKey = generated
                    Log.d(TAG, "New secure key generated in AndroidKeyStore")
                    generated
                } else {
                    val existing = (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
                    cachedKey = existing
                    existing
                }
            } catch (e: Throwable) {
                Log.w(TAG, "AndroidKeyStore unavailable, falling back: ${e.message}")
                null
            }
        }
    }

    fun encrypt(plaintext: String): String {
        if (plaintext.isEmpty()) return ""
        return try {
            val key = getOrCreateSecretKey() ?: return fallbackEncrypt(plaintext)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val encryptedBytes = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))

            val combined = ByteArray(iv.size + encryptedBytes.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(encryptedBytes, 0, combined, iv.size, encryptedBytes.size)

            Base64.getEncoder().encodeToString(combined)
        } catch (e: Throwable) {
            Log.e(TAG, "Encryption error, using fallback", e)
            fallbackEncrypt(plaintext)
        }
    }

    fun decrypt(encryptedValue: String): String {
        if (encryptedValue.isEmpty()) return ""
        if (encryptedValue.startsWith(FALLBACK_PREFIX)) {
            return fallbackDecrypt(encryptedValue)
        }
        return try {
            val combined = Base64.getDecoder().decode(encryptedValue)
            if (combined.size <= IV_SIZE) return encryptedValue

            val iv = ByteArray(IV_SIZE)
            val encryptedBytes = ByteArray(combined.size - IV_SIZE)
            System.arraycopy(combined, 0, iv, 0, IV_SIZE)
            System.arraycopy(combined, IV_SIZE, encryptedBytes, 0, encryptedBytes.size)

            val key = getOrCreateSecretKey() ?: return encryptedValue
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val spec = GCMParameterSpec(128, iv)
            cipher.init(Cipher.DECRYPT_MODE, key, spec)

            String(cipher.doFinal(encryptedBytes), Charsets.UTF_8)
        } catch (e: Throwable) {
            Log.e(TAG, "Decryption error", e)
            encryptedValue
        }
    }

    private fun fallbackEncrypt(plain: String): String {
        val bytes = plain.toByteArray(Charsets.UTF_8)
        val obf = ByteArray(bytes.size)
        val key = 0x5A
        for (i in bytes.indices) {
            obf[i] = (bytes[i].toInt() xor key).toByte()
        }
        return FALLBACK_PREFIX + Base64.getEncoder().encodeToString(obf)
    }

    private fun fallbackDecrypt(crypto: String): String {
        if (!crypto.startsWith(FALLBACK_PREFIX)) return crypto
        return try {
            val clean = crypto.substring(FALLBACK_PREFIX.length)
            val bytes = Base64.getDecoder().decode(clean)
            val plain = ByteArray(bytes.size)
            val key = 0x5A
            for (i in bytes.indices) {
                plain[i] = (bytes[i].toInt() xor key).toByte()
            }
            String(plain, Charsets.UTF_8)
        } catch (e: Throwable) {
            crypto
        }
    }
}
