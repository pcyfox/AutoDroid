package com.autodroid.assistant.data

import com.autodroid.assistant.log.OperationLog
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 删除本机数据：Keystore 别名、密钥目录、说法目录、日志目录、无障碍确认目录。
 * 只动这四个目录，不卸载应用，也不清内存里的停止标志。
 */
class LocalDataEraser(
    private val filesDir: File,
    private val operationLog: OperationLog,
    private val keystore: KeystoreAliasEraser,
    private val alias: String,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /**
     * 五步都做完。某一步失败不打断后面的步骤，全部成功才返回 true。
     * 密钥目录删成功后才删别名：文件还在时保留别名，避免留下解不开的密文。
     */
    suspend fun eraseAll(): Boolean = withContext(ioDispatcher) {
        val secretsRemoved = deleteTree(File(filesDir, LocalData.SECRETS_DIR))
        val aliasRemoved = if (secretsRemoved) runStep { keystore.erase(alias) } else false
        val skillsRemoved = deleteTree(File(filesDir, LocalData.SKILLS_DIR))
        val logsRemoved = operationLog.delete()
        val a11yRemoved = deleteTree(File(filesDir, LocalData.A11Y_DIR))
        aliasRemoved && secretsRemoved && skillsRemoved && logsRemoved && a11yRemoved
    }

    /** 一步抛异常就记失败。取消要继续往外抛，不能当成这一步没删掉。 */
    private fun runStep(block: () -> Boolean): Boolean {
        return try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 删掉一个文件或目录。目标本来没有算成功。
     * 先删里面的内容再删目录本身。符号链接只删链接，不跟着进去。
     */
    private fun deleteTree(target: File): Boolean {
        if (!target.exists()) return true
        return try {
            val path = target.toPath()
            if (Files.isSymbolicLink(path)) {
                Files.delete(path)
                return true
            }
            if (target.isDirectory) {
                val children = target.listFiles() ?: return false
                var childrenRemoved = true
                for (child in children) {
                    if (!deleteTree(child)) childrenRemoved = false
                }
                childrenRemoved && target.delete()
            } else {
                target.delete()
            }
        } catch (e: IOException) {
            false
        }
    }
}
