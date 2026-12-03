package com.autodroid.assistant.log

import com.autodroid.assistant.task.StopReason

/** 要写入操作日志的事件：成功的观察和动作、任务终态、未捕获异常。 */
sealed class LogEvent {
    /**
     * 一次成功的观察或动作。还没有任务时 [task] 写 0。
     * [tool] 是 get_screen、tap_node 或命令目录里的 id；[arg] 只放编号。
     */
    data class Tool(
        val task: Int,
        val tool: String,
        val arg: String? = null,
        val ms: Long? = null,
    ) : LogEvent()

    /**
     * 任务结束。[reason] 为 null 表示完成；非空时按 [StopReason.isFailure] 写前缀。
     * [cause] 是收尾读失败的底层原因，拼在 result 末尾，不单独成字段。
     */
    data class Terminal(
        val task: Int,
        val reason: StopReason?,
        val cause: StopReason? = null,
    ) : LogEvent()

    /** 未捕获异常。只记类名，不记 message 和堆栈。 */
    data class Uncaught(val task: Int, val exceptionClass: String) : LogEvent()
}
