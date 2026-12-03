package com.autodroid.assistant.data

/** 一次加密的结果。IV 由 Keystore 在加密时生成，长度不假设固定。 */
data class EncryptedKey(val iv: ByteArray, val ciphertext: ByteArray)

/**
 * 密钥的保护层。实现不能把明文留在字段或日志里。
 * 三个方法都不向调用方抛异常，失败用 null / false 表示。
 */
interface KeyProtector {

    /** 加密明文。失败返回 null。 */
    fun encrypt(plaintext: ByteArray): EncryptedKey?

    /** 解密。密钥不可用或标签校验失败返回 null，不生成新密钥。 */
    fun decrypt(encrypted: EncryptedKey): ByteArray?

    /** 删除保护密钥。别名本来不存在也算成功。 */
    fun erase(): Boolean
}
