package com.autodroid.assistant.safety

import com.autodroid.assistant.task.StopReason

/**
 * 安全闸对一次观察的结论。[Deny] 只带原因，不带观察，避免判定结果成为可打印或序列化的文字出口。
 */
sealed class SafetyVerdict {

    /** 可以让这次观察进入下一步；PR5 自己不做任何使用。 */
    data object Allow : SafetyVerdict()

    /** 停止原因。停止动作由 PR7 执行，PR5 只返回这个值。 */
    data class Deny(val reason: StopReason) : SafetyVerdict()
}
