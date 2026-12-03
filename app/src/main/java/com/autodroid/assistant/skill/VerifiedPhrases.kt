package com.autodroid.assistant.skill

import com.autodroid.assistant.data.LocalData
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** 说法文件里的一条记录。只有说法和过程名，构建号由命令目录统一把关。 */
data class PhraseEntry(val phrase: String, val procedure: String)

/**
 * 无槽说法的整句匹配。`{n}` 记录还不属于本档，跳过；不做 trim、包含或近义替换。
 * 同一句话有多条记录时取文件里第一条。
 */
fun matchPhrase(entries: List<PhraseEntry>, phrase: String): PhraseEntry? =
    entries.firstOrNull { it.phrase == phrase && !it.phrase.contains(SLOT) }

/** 唯一允许的槽。参数提取属于 PR10 / PR14，本档不执行带槽说法。 */
internal const val SLOT = "{n}"

/**
 * files/skills/verified_phrases.json 的读写。
 * 读取失败或文件损坏当成没有说法；写入用同目录临时文件加原子替换。
 * 文件存在但解析不了时不写回，避免悄悄覆盖使用者仅有的记录。
 */
class VerifiedPhrases(
    private val filesDir: File,
    private val ioDispatcher: CoroutineDispatcher,
) {

    /** 逐条读 phrase 和 procedure，其他字段忽略；文件损坏时返回空列表。 */
    suspend fun load(): List<PhraseEntry> = withContext(ioDispatcher) {
        readEntries() ?: emptyList()
    }

    /**
     * 追加一条并整份写回，按 phrase 去重。目录不存在时先建。
     * 文件损坏、写入或替换失败返回 false，任务结果不变。
     */
    suspend fun save(entry: PhraseEntry): Boolean = withContext(ioDispatcher) {
        try {
            val existing = readEntries() ?: return@withContext false
            val merged = if (existing.any { it.phrase == entry.phrase }) {
                existing
            } else {
                existing + entry
            }
            write(merged)
            true
        } catch (e: Exception) {
            false
        }
    }

    /** 文件不存在、空文件或读失败返回空列表；存在但不是合法结构返回 null。 */
    private fun readEntries(): List<PhraseEntry>? {
        val file = File(skillsDir(), LocalData.VERIFIED_PHRASES_FILE)
        if (!file.exists()) return emptyList()
        val text = try {
            file.readText(Charsets.UTF_8)
        } catch (e: IOException) {
            return emptyList()
        }
        if (text.isBlank()) return emptyList()
        val array = try {
            JSONObject(text).optJSONArray("phrases") ?: return null
        } catch (e: JSONException) {
            return null
        }
        val entries = ArrayList<PhraseEntry>(array.length())
        for (index in 0 until array.length()) {
            val record = array.optJSONObject(index) ?: return null
            val phrase = record.opt("phrase")
            val procedure = record.opt("procedure")
            if (phrase !is String || procedure !is String) return null
            if (phrase.isEmpty() || procedure.isEmpty()) return null
            entries += PhraseEntry(phrase, procedure)
        }
        return entries
    }

    /** 先写同目录临时文件，再原子替换；不支持原子移动时退回普通覆盖。 */
    private fun write(entries: List<PhraseEntry>) {
        val dir = skillsDir()
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
            throw IOException("cannot create ${dir.path}")
        }
        val target = File(dir, LocalData.VERIFIED_PHRASES_FILE)
        val tmp = File(dir, "${LocalData.VERIFIED_PHRASES_FILE}.tmp")
        val phrases = JSONArray()
        for (entry in entries) {
            phrases.put(
                JSONObject()
                    .put("phrase", entry.phrase)
                    .put("procedure", entry.procedure),
            )
        }
        val text = JSONObject().put("phrases", phrases).toString()
        try {
            FileOutputStream(tmp).use { out -> out.write(text.toByteArray(Charsets.UTF_8)) }
            moveIntoPlace(tmp, target)
        } catch (e: IOException) {
            deleteQuietly(tmp)
            throw e
        }
    }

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

    private fun deleteQuietly(file: File) {
        try {
            Files.deleteIfExists(file.toPath())
        } catch (e: IOException) {
            // 留下临时文件不影响正式文件
        }
    }

    private fun skillsDir(): File = File(filesDir, LocalData.SKILLS_DIR)
}
