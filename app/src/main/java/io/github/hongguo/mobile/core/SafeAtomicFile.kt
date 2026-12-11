// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.core

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Pure JVM-testable atomic file primitive with `.bak` crash recovery and `fd.sync()`.
 * Ensures writes never leave truncated JSON files and recovers automatically from `.bak`
 * if a process kill happened mid-rename.
 */
class SafeAtomicFile(val file: File) {
    private val newFile = File(file.parentFile, "${file.name}.new")
    private val bakFile = File(file.parentFile, "${file.name}.bak")

    fun exists(): Boolean = file.exists() || bakFile.exists()

    fun readTextOrNull(): String? {
        if (!file.exists() && bakFile.exists()) {
            runCatching {
                file.parentFile?.let { ensureWritableDir(it) }
                if (!bakFile.renameTo(file)) {
                    bakFile.copyTo(file, overwrite = true)
                    bakFile.delete()
                }
            }
        }
        if (file.exists()) {
            val primary = runCatching { file.readText(StandardCharsets.UTF_8) }.getOrNull()
            if (primary != null) return primary
        }
        if (bakFile.exists()) {
            return runCatching { bakFile.readText(StandardCharsets.UTF_8) }.getOrNull()
        }
        return null
    }

    fun writeText(content: String) {
        val bytes = content.toByteArray(StandardCharsets.UTF_8)
        if (newFile.exists()) newFile.delete()
        newFile.openOutputStreamEnsuringParent().use { fos ->
            fos.write(bytes)
            fos.flush()
            runCatching { fos.fd.sync() }
        }
        if (file.exists()) {
            if (bakFile.exists()) bakFile.delete()
            if (!file.renameTo(bakFile)) {
                file.copyTo(bakFile, overwrite = true)
                file.delete()
            }
        }
        if (!newFile.renameTo(file)) {
            newFile.copyTo(file, overwrite = true)
            newFile.delete()
        }
        if (bakFile.exists()) bakFile.delete()
    }

    fun delete() {
        runCatching {
            if (newFile.exists()) newFile.delete()
            if (file.exists()) file.delete()
            if (bakFile.exists()) bakFile.delete()
        }
    }
}

/**
 * Encrypts sensitive session credentials at rest using AndroidKeyStore AES-GCM.
 * Gracefully degrades to plaintext in pure JVM test environments where AndroidKeyStore is absent,
 * and transparently reads legacy plaintext files for seamless upgrade.
 */
object AuthSecretCipher {
    private const val PREFIX = "ENCv1:"
    private const val KEY_ALIAS = "piguo_auth_aes_gcm_v1"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val GCM_IV_BYTES = 12
    private const val GCM_TAG_BITS = 128

    private fun getOrCreateKey(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey) ?: run {
            val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            kg.init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
            kg.generateKey()
        }
    }.getOrNull()

    fun encryptIfAvailable(plaintext: String): String {
        val key = getOrCreateKey() ?: return plaintext
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
            val combined = ByteArray(iv.size + ciphertext.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
            PREFIX + Base64.getEncoder().encodeToString(combined)
        }.getOrDefault(plaintext)
    }

    fun decryptIfNeeded(stored: String): String? {
        val trimmed = stored.trim()
        if (trimmed.isEmpty()) return null
        if (!trimmed.startsWith(PREFIX)) return trimmed
        val key = getOrCreateKey() ?: return null
        return runCatching {
            val combined = Base64.getDecoder().decode(trimmed.removePrefix(PREFIX))
            if (combined.size <= GCM_IV_BYTES) return@runCatching null
            val iv = combined.copyOfRange(0, GCM_IV_BYTES)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(
                cipher.doFinal(combined, GCM_IV_BYTES, combined.size - GCM_IV_BYTES),
                StandardCharsets.UTF_8
            )
        }.getOrNull()
    }
}
