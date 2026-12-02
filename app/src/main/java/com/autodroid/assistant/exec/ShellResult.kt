package com.autodroid.assistant.exec

/**
 * 一条 root 命令的结果。
 * 命令没执行成时退出码是 -1，标准输出和错误输出为空。
 */
data class ShellResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    /** 等待超过时限。当时的 shell 已被关掉，下次调用会重建。 */
    val timedOut: Boolean,
    /** 等待期间 shell 已经退出，或等待被中断。 */
    val cancelled: Boolean,
)
