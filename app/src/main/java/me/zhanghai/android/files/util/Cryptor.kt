/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts/decrypts secrets at rest with an AES-256-GCM key held in Android Keystore
 * (modeled after MoDuFTP's credential storage). The key is hardware-backed where available
 * and cannot be exported.
 *
 * Ciphertext format: "enc1:" + Base64(IV || ciphertext). Anything without the prefix is treated
 * as legacy plain text, so existing data keeps working and is re-encrypted on the next write.
 *
 * MoDuFiles note: the key alias used to be the misspelled "mudofiles_storage_key"; it is read as
 * a fallback so that values written by v1.0.5-v1.0.12 stay readable, while every write now uses
 * the correct "modufiles_storage_key".
 */
object Cryptor {

    private const val KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "modufiles_storage_key"
    private const val LEGACY_KEY_ALIAS = "mudofiles_storage_key"
    private const val PREFIX = "enc1:"
    private const val GCM_IV_LENGTH_BYTES = 12
    private const val GCM_TAG_LENGTH_BITS = 128

    // A value that could not be decrypted with either key.
    private val unreadablePrefix = "unreadable:"

    @Volatile
    private var cachedKey: SecretKey? = null

    private fun loadKey(alias: String): SecretKey? =
        KeyStore.getInstance(KEYSTORE).apply { load(null) }.getKey(alias, null) as? SecretKey

    private fun getOrCreateKey(): SecretKey {
        cachedKey?.let { return it }
        val existing = loadKey(KEY_ALIAS) ?: loadKey(LEGACY_KEY_ALIAS)
        val key = existing ?: run {
            val generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, KEYSTORE
            )
            generator.init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
            generator.generateKey()
        }
        cachedKey = key
        return key
    }

    fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val cipherText = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val bytes = ByteArray(iv.size + cipherText.size)
        iv.copyInto(bytes)
        cipherText.copyInto(bytes, iv.size)
        return PREFIX + Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    fun decrypt(value: String): String {
        if (!value.startsWith(PREFIX)) {
            // Legacy plain text value; return as-is.
            return value
        }
        val bytes = Base64.decode(value.substring(PREFIX.length), Base64.NO_WRAP)
        val iv = bytes.copyOfRange(0, GCM_IV_LENGTH_BYTES)
        val cipherText = bytes.copyOfRange(GCM_IV_LENGTH_BYTES, bytes.size)
        // Try the current alias first, then the misspelled legacy one written before v1.0.23.
        var lastError: Exception? = null
        for (alias in listOf(KEY_ALIAS, LEGACY_KEY_ALIAS)) {
            val key = try {
                loadKey(alias)
            } catch (e: Exception) {
                e.printStackTrace()
                null
            } ?: continue
            try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
                return String(cipher.doFinal(cipherText), Charsets.UTF_8)
            } catch (e: Exception) {
                lastError = e
            }
        }
        lastError?.printStackTrace()
        return unreadablePrefix + value
    }

    /** Decrypts [value] when possible; encrypted-but-unreadable values never leak here. */
    fun decryptOrPlain(value: String): String = try {
        decrypt(value)
    } catch (e: Exception) {
        e.printStackTrace()
        value
    }

    /** Whether a decrypted value is actually available (used to avoid clobbering good data). */
    fun isUnreadable(value: String): Boolean = value.startsWith(unreadablePrefix)
}
