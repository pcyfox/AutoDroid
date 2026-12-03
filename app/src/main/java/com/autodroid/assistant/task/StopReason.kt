package com.autodroid.assistant.task

/**
 * 任务停止原因。枚举名会原样写进日志，例如 stop:UserStop。
 * [isFailure] 为真时前缀用 fail，否则用 stop。
 */
enum class StopReason(val isFailure: Boolean) {
    /** 使用者在设置里按下停止。 */
    UserStop(false),

    /** 观察里没有任何文字、描述或可点击节点。 */
    HollowDump(false),

    /** 观察命中锁屏标记。 */
    SensitiveLockscreen(false),

    /** 无法判断是哪一种界面，或观察里出现通知栏节点。 */
    ScreenUnclear(false),

    /** 观察里有密码框。 */
    SensitivePassword(false),

    /** 观察的文字命中支付词表。 */
    SensitivePayment(false),

    /** 一次观察的节点数超过上限。 */
    NodeLimit(false),
}
