package com.autodroid.assistant.data

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 检查清单只看密文文件在不在，不解密也不访问 Keystore。 */
enum class ApiKeyState { Saved, NotSaved }

/**
 * 加密密钥文件的唯一入口。文件在 files/secrets/api_key.bin，先写同目录 .tmp 再原子替换。
 * 不缓存明文；所有操作串行化，状态只按密文文件存在与否刷新。
 */
class ApiKeyStore(
    private val filesDir: File,
    private val protector: KeyProtector,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    private val _state = MutableStateFlow(ApiKeyState.NotSaved)

    /** 当前清单状态。初值 NotSaved，refresh / save / clear 之后更新。 */
    val state: StateFlow<ApiKeyState> = _state.asStateFlow()

    private val mutex = Mutex()
    private val secretFile = File(File(filesDir, LocalData.SECRETS_DIR), LocalData.API_KEY_FILE)
    private val tempFile = File(secretFile.parentFile, "${LocalData.API_KEY_FILE}.tmp")

    /** 公开入口只取一次锁；save / clear 的持锁段调用不取锁的 refreshLocked。 */
    suspend fun refresh() = withContext(ioDispatcher) {
        mutex.withLock { refreshLocked() }
    }

    /** 去掉首尾空白后加密保存。空串、超长、加密或写文件失败都返回 false，旧文件不动。 */
    suspend fun save(key: String): Boolean = withContext(ioDispatcher) {
        mutex.withLock {
            val plaintext = key.trim().toByteArray(Charsets.UTF_8)
            try {
                if (plaintext.isEmpty() || plaintext.size > ApiKeyFileFormat.MAX_KEY_BYTES) {
                    return@withLock false
                }
                val encrypted = protector.encrypt(plaintext) ?: return@withLock false
                val bytes = ApiKeyFileFormat.encode(encrypted) ?: return@withLock false
                val directory = secretFile.parentFile ?: return@withLock false
                if (!directory.isDirectory && !directory.mkdirs()) return@withLock false
                if (!writeAndReplace(bytes)) return@withLock false
                refreshLocked()
                true
            } finally {
                // 明文只存在于这次调用里，返回前清零。
                plaintext.fill(0)
            }
        }
    }

    /** 每次从文件和 Keystore 解出一份新数组，不缓存。没有可用密钥时返回 null。 */
    suspend fun load(): ByteArray? = withContext(ioDispatcher) {
        mutex.withLock {
            try {
                if (!secretFile.isFile || secretFile.length() > ApiKeyFileFormat.MAX_FILE_BYTES) {
                    return@withLock null
                }
                val bytes = secretFile.readBytes()
                if (bytes.size > ApiKeyFileFormat.MAX_FILE_BYTES) return@withLock null
                val encrypted = ApiKeyFileFormat.decode(bytes) ?: return@withLock null
                protector.decrypt(encrypted)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
    }

    /**
     * 先删文件、再删别名；文件删不掉时不删别名，避免留下「文件在、别名没了」。
     * 别名删失败只留下无害的孤儿别名，状态按文件是否还在刷新。
     */
    suspend fun clear(): Boolean = withContext(ioDispatcher) {
        mutex.withLock {
            try {
                val secretRemoved = delete(secretFile)
                val tempRemoved = delete(tempFile)
                if (!secretRemoved || !tempRemoved) return@withLock false
                try {
                    protector.erase()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false
                }
            } finally {
                refreshLocked()
            }
        }
    }

    /** 文件存在就是已保存。损坏文件也按已保存显示，这是清单的既定口径。 */
    private fun refreshLocked() {
        _state.value = if (secretFile.isFile) ApiKeyState.Saved else ApiKeyState.NotSaved
    }

    private fun writeAndReplace(bytes: ByteArray): Boolean {
        return try {
            tempFile.writeBytes(bytes)
            moveTemp()
        } catch (e: CancellationException) {
            tempFile.delete()
            throw e
        } catch (e: Exception) {
            tempFile.delete()
            false
        }
    }

    /** 优先原子替换；文件系统不支持原子移动时退回普通替换，和日志、说法文件同一套写法。 */
    private fun moveTemp(): Boolean {
        val source = tempFile.toPath()
        val target = secretFile.toPath()
        return try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            true
        } catch (e: AtomicMoveNotSupportedException) {
            try {
                Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
                true
            } catch (e: IOException) {
                false
            }
        } catch (e: IOException) {
            false
        }
    }

    private fun delete(file: File): Boolean {
        return try {
            !file.exists() || (file.delete() && !file.exists())
        } catch (e: Exception) {
            false
        }
    }
}

/** 密钥文件的二进制格式：版本、IV 长度、IV、GCM 密文。解析不分配超过上限的缓冲区。 */
internal object ApiKeyFileFormat {
    const val VERSION: Byte = 0x01
    const val MAX_KEY_BYTES = 4096
    const val MAX_FILE_BYTES = 64 * 1024

    private const val TAG_BYTES = 16
    private const val MIN_IV_BYTES = 1
    private const val MAX_IV_BYTES = 32

    fun encode(encrypted: EncryptedKey): ByteArray? {
        val iv = encrypted.iv
        if (iv.size !in MIN_IV_BYTES..MAX_IV_BYTES) return null
        if (encrypted.ciphertext.size < TAG_BYTES) return null
        return ByteArray(2 + iv.size + encrypted.ciphertext.size).also { bytes ->
            bytes[0] = VERSION
            bytes[1] = iv.size.toByte()
            iv.copyInto(bytes, 2)
            encrypted.ciphertext.copyInto(bytes, 2 + iv.size)
        }
    }

    fun decode(bytes: ByteArray): EncryptedKey? {
        if (bytes.size > MAX_FILE_BYTES || bytes.size < 2 + MIN_IV_BYTES + TAG_BYTES) return null
        if (bytes[0] != VERSION) return null
        val ivLength = bytes[1].toInt() and 0xFF
        if (ivLength !in MIN_IV_BYTES..MAX_IV_BYTES) return null
        val ciphertextStart = 2 + ivLength
        if (bytes.size < ciphertextStart + TAG_BYTES) return null
        return EncryptedKey(
            iv = bytes.copyOfRange(2, ciphertextStart),
            ciphertext = bytes.copyOfRange(ciphertextStart, bytes.size),
        )
    }
}
