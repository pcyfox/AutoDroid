package com.autodroid.assistant.exec

/** root shell 的调用面。设备检查和以后的命令都走这里，测试可以换假实现。 */
interface ShellRunner {
    /** 确保进程里有 root shell。拿到 uid=0 返回 true，否则返回 false。 */
    suspend fun ensureRootShell(): Boolean

    /**
     * 在 root shell 上执行一条命令。
     * 命令在同一条后台线程上排队，默认最多等 15 秒。
     */
    suspend fun exec(command: String, timeoutSec: Int = 15): ShellResult

    /**
     * 关掉进程里的 shell，让正在等待的命令以 cancelled 返回。
     * 调用方负责把它放到专用的关闭线程，不排在正在等待的命令后面。
     */
    fun close()
}
