package com.autodroid.assistant.task

import com.autodroid.assistant.log.LogEvent
import com.autodroid.assistant.log.LogSink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * 进程内的停止标志。第一次请求生效，之后的请求忽略。
 * 进程被杀掉后标志消失，日志文件还在。
 */
class StopController(
    private val log: LogSink,
    private val scope: CoroutineScope,
) {
    private val _reason = MutableStateFlow<StopReason?>(null)

    /** 已经请求的停止原因。还没请求时是 null。 */
    val reason: StateFlow<StopReason?> = _reason.asStateFlow()

    /**
     * 请求停止。第一次记下原因并返回 true，同时异步写一行日志。
     * 再次请求返回 false，不再写日志。日志写失败也不撤销已经设上的标志。
     */
    fun request(reason: StopReason): Boolean {
        if (!_reason.compareAndSet(null, reason)) return false
        scope.launch {
            try {
                log.append(LogEvent.Terminal(task = 0, reason = reason))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 日志失败不影响已经设置的停止标志
            }
        }
        return true
    }

    /** 清掉停止标志，供下次任务开始时使用。设置页没有这个入口。 */
    fun clear() {
        _reason.value = null
    }
}
