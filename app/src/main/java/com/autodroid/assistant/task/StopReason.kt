package com.autodroid.assistant.task

/**
 * 任务停止原因。枚举名会原样写进日志，例如 stop:UserStop。
 * [isFailure] 为真时前缀用 fail，否则用 stop。
 */
enum class StopReason(val isFailure: Boolean) {
    /** 使用者在设置里按下停止。 */
    UserStop(false),
}
