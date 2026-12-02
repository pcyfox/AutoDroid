package com.autodroid.assistant.log

import com.autodroid.assistant.task.StopReason

/** 要写入操作日志的事件。目前只有停止和未捕获异常。 */
sealed class LogEvent {
    /** 任务结束。还没有任务时 [task] 写 0。[reason] 决定日志是 stop 还是 fail。 */
    data class Terminal(val task: Int, val reason: StopReason) : LogEvent()

    /** 未捕获异常。只记类名，不记 message 和堆栈。 */
    data class Uncaught(val task: Int, val exceptionClass: String) : LogEvent()
}
