package com.autodroid.assistant.log

/**
 * 未捕获异常时先写一行 fail:Uncaught:类名，再交给原来的处理器。
 * 日志里只有类名。写失败也要继续交给原来的处理器。
 * [taskNumber] 取当前任务序号，还没有任务时为 0。
 */
class UncaughtExceptionLogger(
    private val log: LogSink,
    private val previous: Thread.UncaughtExceptionHandler?,
    private val taskNumber: () -> Int = { 0 },
) : Thread.UncaughtExceptionHandler {

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        try {
            log.appendBlocking(
                LogEvent.Uncaught(
                    task = taskNumber(),
                    exceptionClass = throwable.javaClass.name,
                ),
            )
        } catch (ignored: Throwable) {
            // 日志失败也要交给原来的处理器
        }
        previous?.uncaughtException(thread, throwable)
    }
}
