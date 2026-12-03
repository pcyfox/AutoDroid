package com.autodroid.assistant.perception

import com.autodroid.assistant.exec.ShellRunner
import java.io.File
import java.io.IOException

/**
 * 用唯一 root shell 做一次 dump 并解析成观察。
 * 临时文件固定在 cacheDir/ui-dump.xml，不写共享存储；成功、失败、取消和异常都删除。
 */
class ScreenDumper(
    private val shell: ShellRunner,
    private val cacheDir: File,
) {

    /** 成功解析一次加一。失败、取消和解析失败不消耗编号。 */
    private var observationId = 0L

    /** 依次预删除、预创建、执行命令、检查文件并解析；临时文件在 finally 删除。 */
    suspend fun read(): DumpResult {
        // 上次异常退出可能留下旧 XML；删不掉就不执行命令，避免读到旧内容。
        if (!DumpFile.delete(cacheDir)) return DumpResult.Failed

        val file = DumpFile.inCache(cacheDir)
        // 由应用预创建，让属主和 SELinux 标签属于应用，root 的 dump 覆盖同一 inode。
        if (!precreate(file)) return DumpResult.Failed

        return try {
            dump(file)
        } finally {
            // 删不掉不改变本次结果，留给下次预删除或进程启动清理。
            DumpFile.delete(cacheDir)
        }
    }

    private suspend fun dump(file: File): DumpResult {
        val result = shell.exec(DUMP_COMMAND + file.absolutePath)
        if (result.cancelled) return DumpResult.Cancelled
        // 超时沿用 RootShell 的 15 秒，不重试、不轮询。
        if (result.timedOut || result.exitCode != 0) return DumpResult.Failed
        // 退出码为 0 但没留下可解析文件，也算失败。
        if (!file.isFile || file.length() == 0L) return DumpResult.Failed
        val nodes = DumpParser.parse(file) ?: return DumpResult.Failed
        observationId += 1
        return DumpResult.Success(Observation(observationId, nodes))
    }

    /** 预创建失败时先清掉可能残留的文件再返回 false。 */
    private fun precreate(file: File): Boolean = try {
        file.createNewFile()
        file.isFile
    } catch (e: IOException) {
        DumpFile.delete(cacheDir)
        false
    } catch (e: SecurityException) {
        DumpFile.delete(cacheDir)
        false
    }

    companion object {
        /** 已经在 root shell 里，不再套 su；路径没有空格，不加引号，也不加 --compressed。 */
        private const val DUMP_COMMAND = "uiautomator dump "
    }
}
