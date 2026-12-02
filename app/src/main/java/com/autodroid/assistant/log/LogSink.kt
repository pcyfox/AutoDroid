package com.autodroid.assistant.log

/** 写日志的入口。停止标志和崩溃处理只依赖它，不直接碰文件。 */
interface LogSink {
    /** 正常路径追加一行。写失败时丢掉这一行，不抛给调用方。 */
    suspend fun append(event: LogEvent)

    /** 崩溃路径追加一行。拿不到锁或写失败就放弃，不能拖住进程退出。 */
    fun appendBlocking(event: LogEvent)
}
