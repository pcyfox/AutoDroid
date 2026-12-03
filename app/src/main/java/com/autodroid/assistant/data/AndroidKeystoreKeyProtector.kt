package com.autodroid.assistant.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Android Keystore 里的 AES-256-GCM 密钥。密钥不可导出，加密和解密都不要求用户认证。
 * 别名存在就直接复用；解密只取已有密钥，缺别名时不生成，避免把旧密文变成永远解不开的数据。
 */
class AndroidKeystoreKeyProtector(
    private val alias: String,
    private val aliasEraser: KeystoreAliasEraser = AndroidKeystoreAliasEraser(),
    /** 测试用：跳过 StrongBox 那次尝试，直接落到 TEE。生产保持 false。 */
    private val forceStrongBoxUnavailable: Boolean = false,
) : KeyProtector {

    override fun encrypt(plaintext: ByteArray): EncryptedKey? {
        return try {
            val key = getOrCreateKey() ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            // 随机化加密由 Keystore 负责，IV 从 Cipher 取，调用方不自带。
            EncryptedKey(iv = cipher.iv, ciphertext = cipher.doFinal(plaintext))
        } catch (e: Exception) {
            null
        }
    }

    override fun decrypt(encrypted: EncryptedKey): ByteArray? {
        return try {
            val key = getExistingKey() ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                key,
                GCMParameterSpec(TAG_BITS, encrypted.iv),
            )
            cipher.doFinal(encrypted.ciphertext)
        } catch (e: Exception) {
            null
        }
    }

    override fun erase(): Boolean {
        return try {
            aliasEraser.erase(alias)
        } catch (e: Exception) {
            false
        }
    }

    /** 只取已有别名。别名存在但不是 AES SecretKey 时按不可用处理，不自动删除。 */
    private fun getExistingKey(): SecretKey? {
        val keyStore = openKeyStore() ?: return null
        return existingKey(keyStore)
    }

    private fun existingKey(keyStore: KeyStore): SecretKey? {
        if (!keyStore.containsAlias(alias)) return null
        val entry = keyStore.getEntry(alias, null) as? KeyStore.SecretKeyEntry ?: return null
        val key = entry.secretKey
        return if (key.algorithm.equals(KEY_ALGORITHM_AES, ignoreCase = true)) key else null
    }

    private fun getOrCreateKey(): SecretKey? {
        val keyStore = openKeyStore() ?: return null
        existingKey(keyStore)?.let { return it }
        if (keyStore.containsAlias(alias)) return null
        return generateKey()
    }

    /**
     * 第一次生成用 StrongBox；只有这一次尝试被 try 包住，StrongBox 不可用时去掉标志再用 TEE 生成。
     * TEE 的错误和别的 Keystore 错误不按「没有 StrongBox」处理。
     */
    private fun generateKey(): SecretKey? {
        if (!forceStrongBoxUnavailable) {
            try {
                return generate(strongBox = true)
            } catch (e: StrongBoxUnavailableException) {
                // 落到下面的 TEE 尝试。
            } catch (e: ProviderException) {
                // Pixel 可能用 ProviderException 报告 StrongBox 不可用，范围仍只包住这一次尝试。
            }
        }
        return try {
            generate(strongBox = false)
        } catch (e: Exception) {
            null
        }
    }

    private fun generate(strongBox: Boolean): SecretKey {
        val generator = KeyGenerator.getInstance(KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val builder = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KEY_SIZE_BITS)
            .setUserAuthenticationRequired(false)
        if (strongBox) {
            builder.setIsStrongBoxBacked(true)
        }
        generator.init(builder.build())
        return generator.generateKey()
    }

    private fun openKeyStore(): KeyStore? {
        return try {
            KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        } catch (e: Exception) {
            null
        }
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALGORITHM_AES = "AES"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_SIZE_BITS = 256
        const val TAG_BITS = 128
    }
}
