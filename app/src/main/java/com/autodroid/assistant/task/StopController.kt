package com.autodroid.assistant.task

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 进程内的停止标志。第一次请求生效，之后的请求忽略。
 * 进程被杀掉后标志消失，日志文件还在。
 * 停止行由 TaskEngine 按任务序号写，这里只留标志，避免同一次停止出现两行。
 */
class StopController {

    private val _reason = MutableStateFlow<StopReason?>(null)

    /** 已经请求的停止原因。还没请求时是 null。 */
    val reason: StateFlow<StopReason?> = _reason.asStateFlow()

    /** 第一次记下原因并返回 true，再次请求返回 false。 */
    fun request(reason: StopReason): Boolean = _reason.compareAndSet(null, reason)

    /** 清掉停止标志，供下次任务开始时使用。 */
    fun clear() {
        _reason.value = null
    }
}
