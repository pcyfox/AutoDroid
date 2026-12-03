package com.autodroid.assistant.probe

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Clock
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * files/a11y/confirmation.json 的唯一入口。
 * [confirmation] 只保留当前构建可用的记录；解析失败、读失败或构建号不符时置 null，
 * 这样确认页不会把旧构建的三项「通过」当成当前结果。
 */
class A11yConfirmationStore(
    private val file: File,
    private val build: String,
    private val clock: Clock,
    private val ioDispatcher: CoroutineDispatcher,
) {

    private val _state = MutableStateFlow(A11yConfirmationState.Unconfirmed)

    /** 检查清单用的状态。读文件失败时保持未确认。 */
    val state: StateFlow<A11yConfirmationState> = _state.asStateFlow()

    private val _confirmation = MutableStateFlow<A11yConfirmation?>(null)

    /** 当前构建可用的记录。不可用时为 null。 */
    val confirmation: StateFlow<A11yConfirmation?> = _confirmation.asStateFlow()

    /** 在 IO 上读一次文件。文件不存在或读失败不创建文件。 */
    suspend fun refresh() = withContext(ioDispatcher) {
        val text = try {
            if (file.isFile) file.readText(Charsets.UTF_8) else null
        } catch (e: IOException) {
            null
        }
        val record = parseConfirmation(text)
        val next = stateFor(record, build)
        _state.value = next
        _confirmation.value = currentBuildRecord(record, next)
    }

    /** 用当前构建号和现在的时间组装一份记录，不读写文件。 */
    fun newConfirmation(
        coexistsWithScene: Boolean,
        readsLauncherNodes: Boolean,
        writesChineseText: Boolean,
    ): A11yConfirmation = A11yConfirmation(
        build = build,
        coexistsWithScene = coexistsWithScene,
        readsLauncherNodes = readsLauncherNodes,
        writesChineseText = writesChineseText,
        confirmedAt = OffsetDateTime.now(clock).format(CONFIRMED_AT_FORMAT),
    )

    /**
     * 整份覆盖。先写同目录临时文件再原子替换；失败时删临时文件、保留旧文件、不更新状态。
     * 成功才更新两个流，不把内存里的结果当成已保存。
     */
    suspend fun save(record: A11yConfirmation): Boolean = withContext(ioDispatcher) {
        val dir = file.parentFile
        val tmp = File(dir, "${file.name}.tmp")
        try {
            if (dir != null && !dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
                throw IOException("cannot create ${dir.path}")
            }
            FileOutputStream(tmp).use { out ->
                out.write(encodeConfirmation(record).toByteArray(Charsets.UTF_8))
            }
            moveIntoPlace(tmp, file)
        } catch (e: IOException) {
            deleteQuietly(tmp)
            return@withContext false
        }
        val next = stateFor(record, build)
        _state.value = next
        _confirmation.value = currentBuildRecord(record, next)
        true
    }

    private fun currentBuildRecord(
        record: A11yConfirmation?,
        state: A11yConfirmationState,
    ): A11yConfirmation? =
        if (state == A11yConfirmationState.Unconfirmed) null else record

    /** 同目录下原子替换。文件系统不支持时退回普通覆盖。 */
    private fun moveIntoPlace(tmp: File, target: File) {
        val source = tmp.toPath()
        val dest = target.toPath()
        try {
            Files.move(
                source,
                dest,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(source, dest, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun deleteQuietly(tmp: File) {
        try {
            Files.deleteIfExists(tmp.toPath())
        } catch (e: IOException) {
            // 临时文件留着也不影响旧记录，下次保存会再覆盖。
        }
    }

    private companion object {
        /** 固定到秒，秒为 0 时也写出 :00，和计划示例一致。 */
        val CONFIRMED_AT_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")
    }
}
