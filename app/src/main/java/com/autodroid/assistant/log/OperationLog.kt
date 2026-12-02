package com.autodroid.assistant.log

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

/**
 * files/logs/ops.jsonl 的唯一入口。
 * 保留 7 天或 1 MiB，先到先滚。某一行写失败不影响调用方的结果。
 */
class OperationLog(
    private val file: File,
    private val clock: Clock,
    private val ioDispatcher: CoroutineDispatcher,
) : LogSink {

    /** 所有读写共用这一把锁。只在 IO 线程或崩溃线程上持有，持有期间不做挂起调用。 */
    private val lock = ReentrantLock()

    /** 追加一行。放得下就写到文件末尾，否则先丢掉过期和超限的旧行再整体替换。 */
    override suspend fun append(event: LogEvent) {
        withContext(ioDispatcher) {
            lock.withLock {
                try {
                    appendLocked(event)
                } catch (e: IOException) {
                    // 这一行丢失，不改变调用方的结果
                }
            }
        }
    }

    /** 崩溃线程上直接追加，不整理。2 秒拿不到锁就放弃这一行。 */
    override fun appendBlocking(event: LogEvent) {
        val acquired = try {
            lock.tryLock(LOCK_WAIT_SECONDS, TimeUnit.SECONDS)
        } catch (e: InterruptedException) {
            return
        }
        if (!acquired) return
        try {
            try {
                directAppendLocked(event)
            } catch (e: IOException) {
                // 崩溃行丢失，原处理器仍要执行
            }
        } finally {
            lock.unlock()
        }
    }

    /**
     * 读出仍在保留期内的行，从旧到新，不含行尾换行。
     * 内容有变化才写回。读或写失败时返回空列表，原文件保留。
     */
    suspend fun snapshot(): List<String> = withContext(ioDispatcher) {
        lock.withLock {
            try {
                readFilterRewrite()
            } catch (e: IOException) {
                emptyList()
            }
        }
    }

    /** 启动时整理一次。文件不存在或读失败就保持原样。 */
    suspend fun prune() {
        snapshot()
    }

    /** 删掉日志文件和临时文件，留下 logs 目录。 */
    suspend fun clear(): Boolean = withContext(ioDispatcher) {
        lock.withLock {
            try {
                Files.deleteIfExists(file.toPath())
                Files.deleteIfExists(tmpFile().toPath())
                true
            } catch (e: IOException) {
                false
            }
        }
    }

    /** 删掉日志文件、临时文件和 logs 目录。删除本机数据时用。目录本来没有也算成功。 */
    suspend fun delete(): Boolean = withContext(ioDispatcher) {
        lock.withLock {
            try {
                Files.deleteIfExists(file.toPath())
                Files.deleteIfExists(tmpFile().toPath())
                val parent = file.parentFile
                if (parent != null && parent.exists()) {
                    Files.delete(parent.toPath())
                }
                true
            } catch (e: IOException) {
                false
            }
        }
    }

    /** 普通追加。第一行还在 7 天内且加上新行不超过 1 MiB 时直接写到末尾。 */
    private fun appendLocked(event: LogEvent) {
        ensureParent()
        val incoming = encodedBytes(event)
        if (canFastAppend(incoming.size)) {
            FileOutputStream(file, true).use { stream -> stream.write(incoming) }
            return
        }
        val now = OffsetDateTime.now(clock)
        val existing = if (file.isFile) file.readLines(Charsets.UTF_8) else emptyList()
        val fresh = existing.filter { line -> keepLine(line, now) }
        rewrite(dropOldest(fresh, incoming.size), incoming)
    }

    /** 崩溃路径只追加，不整理。文件可以暂时超过 1 MiB，下次启动再收。 */
    private fun directAppendLocked(event: LogEvent) {
        ensureParent()
        val incoming = encodedBytes(event)
        FileOutputStream(file, true).use { stream -> stream.write(incoming) }
    }

    /** 读出仍保留的行。内容有变化才写回；写回失败时留下原文件并返回空列表。 */
    private fun readFilterRewrite(): List<String> {
        if (!file.exists()) return emptyList()
        if (!file.isFile) throw IOException("log path is not a file")
        val original = file.readLines(Charsets.UTF_8)
        val now = OffsetDateTime.now(clock)
        val fresh = original.filter { line -> keepLine(line, now) }
        val kept = dropOldest(fresh, incoming = 0)
        if (kept != original) {
            try {
                rewrite(kept, incoming = null)
            } catch (e: IOException) {
                deleteTmpQuietly()
                return emptyList()
            }
        }
        return kept
    }

    /** 文件存在、第一行未过期，且加上新行不超过 1 MiB，就可以直接追加。 */
    private fun canFastAppend(incoming: Int): Boolean {
        if (!file.isFile) return false
        val first = readFirstLine() ?: return false
        val time = lineTime(first) ?: return false
        val now = OffsetDateTime.now(clock)
        if (Duration.between(time, now) > RETENTION) return false
        return file.length() + incoming <= MAX_BYTES
    }

    private fun readFirstLine(): String? {
        if (!file.isFile || file.length() == 0L) return null
        InputStreamReader(file.inputStream(), Charsets.UTF_8).buffered().use { reader ->
            return reader.readLine()
        }
    }

    /** 时间能解析，并且距离现在不超过 7 天。读不出时间的行丢掉。 */
    private fun keepLine(line: String, now: OffsetDateTime): Boolean {
        val time = lineTime(line) ?: return false
        return Duration.between(time, now) <= RETENTION
    }

    private fun lineTime(line: String): OffsetDateTime? {
        if (line.isEmpty()) return null
        return try {
            val json = JSONObject(line)
            if (!json.has("t")) return null
            OffsetDateTime.parse(json.getString("t"))
        } catch (e: JSONException) {
            null
        } catch (e: DateTimeParseException) {
            null
        }
    }

    /** 从最旧的一行开始丢，直到剩下的行加上新内容不超过 1 MiB。新内容不在这个列表里，所以不会被丢掉。 */
    private fun dropOldest(lines: List<String>, incoming: Int): List<String> {
        if (lines.isEmpty()) return lines
        val sizes = lines.map { line -> lineBytes(line) }
        var total = sizes.sum() + incoming
        var start = 0
        while (start < lines.size && total > MAX_BYTES) {
            total -= sizes[start]
            start += 1
        }
        return lines.subList(start, lines.size)
    }

    /** 把保留的行和新行写到临时文件，再替换正式文件。 */
    private fun rewrite(lines: List<String>, incoming: ByteArray?) {
        val tmp = tmpFile()
        try {
            FileOutputStream(tmp).use { out ->
                for (line in lines) {
                    out.write(line.toByteArray(Charsets.UTF_8))
                    out.write('\n'.code)
                }
                if (incoming != null) {
                    out.write(incoming)
                }
            }
            moveIntoPlace(tmp, file)
        } catch (e: IOException) {
            deleteTmpQuietly()
            throw e
        }
    }

    /** 同目录下用原子替换。文件系统不支持时再普通覆盖。不先删正式文件。 */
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

    private fun encodedBytes(event: LogEvent): ByteArray {
        val time = OffsetDateTime.now(clock).withNano(0)
        val line = LogLine.encode(LogLine.record(event, time))
        return (line + "\n").toByteArray(Charsets.UTF_8)
    }

    private fun ensureParent() {
        val parent = file.parentFile ?: return
        if (parent.isDirectory) return
        if (!parent.mkdirs() && !parent.isDirectory) {
            throw IOException("cannot create ${parent.path}")
        }
    }

    private fun tmpFile(): File = File(file.parentFile, "${file.name}.tmp")

    private fun deleteTmpQuietly() {
        try {
            Files.deleteIfExists(tmpFile().toPath())
        } catch (e: IOException) {
            // 原日志还在，临时文件留到下次清空或删除
        }
    }

    private fun lineBytes(line: String): Int = line.toByteArray(Charsets.UTF_8).size + 1

    private companion object {
        /** 超过这个时间的行在整理时丢掉。 */
        val RETENTION: Duration = Duration.ofDays(7)

        /** 日志文件上限，含每行末尾的换行。 */
        const val MAX_BYTES = 1024 * 1024

        /** 崩溃路径等待锁的最长时间。拿不到就放弃这一行。 */
        const val LOCK_WAIT_SECONDS = 2L
    }
}
