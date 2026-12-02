package com.autodroid.assistant.log

/**
 * 未捕获异常时先写一行 fail:Uncaught:类名，再交给原来的处理器。
 * 日志里只有类名。写失败也要继续交给原来的处理器。
 */
class UncaughtExceptionLogger(
    private val log: LogSink,
    private val previous: Thread.UncaughtExceptionHandler?,
) : Thread.UncaughtExceptionHandler {

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        try {
            log.appendBlocking(
                LogEvent.Uncaught(
                    task = 0,
                    exceptionClass = throwable.javaClass.name,
                ),
            )
        } catch (ignored: Throwable) {
            // 日志失败也要交给原来的处理器
        }
        previous?.uncaughtException(thread, throwable)
    }
}
