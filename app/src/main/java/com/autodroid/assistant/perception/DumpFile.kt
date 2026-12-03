package com.autodroid.assistant.perception

import java.io.File

/**
 * dump 临时文件的固定名字和删除。
 * 固定名字让启动清理不扫描缓存目录，也让残留文件和本次 dump 一一对应。
 */
object DumpFile {

    const val NAME = "ui-dump.xml"

    /** 应用缓存目录里的 dump 临时文件。不用 filesDir，不用共享存储。 */
    fun inCache(cacheDir: File): File = File(cacheDir, NAME)

    /** 删掉临时文件。文件本来不存在也算成功，删除后复查一次是否真的没了。 */
    fun delete(cacheDir: File): Boolean {
        val file = inCache(cacheDir)
        if (!file.exists()) return true
        return try {
            file.delete()
            !file.exists()
        } catch (e: SecurityException) {
            // 删不掉时保持文件，调用方按需要返回失败。
            false
        }
    }
}
