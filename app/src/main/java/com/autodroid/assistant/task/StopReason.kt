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

    /** 当前构建号不等于命令目录记录的构建号，不跑旧命令。 */
    BuildMismatch(false),

    /** 节点编号不属于调用方期望的观察，或点击前前台包与目标不一致。 */
    NodeIdExpired(false),

    /** 包名未安装或不在已验证应用清单里。 */
    AppNotVerified(false),

    /** 单条命令超过 15 秒，shell 已被关掉。 */
    CommandTimeout(true),

    /** 命令退出码非 0，或按目录规则不允许空 stdout 却为空。 */
    CommandFailed(true),

    /** 建成 shell 之后该实例的 isRoot() 为假。 */
    NoRoot(true),

    /** getenforce 正常结束但不是 Enforcing。停止引起的取消不算。 */
    SelinuxNotEnforcing(true),

    /** 没有命中本地说法，而本档还没有云端入口可用。句子不离开手机。 */
    ApiKeyMissing(false),

    /** dump 失败；收尾读失败时作为 TrailingObservationFailed 的底层原因。 */
    DumpFailed(true),

    /** 动作后的结构指纹与动作前相同。 */
    NoScreenChange(false),

    /** 观察次数用尽。本档只可能由缩小上限的测试夹具产生。 */
    ObservationLimit(false),

    /** 动作次数用尽，动作没有提交。 */
    ActionLimit(false),

    /** 过程最后一次读取失败。日志里带底层原因，例如 :DumpFailed。 */
    TrailingObservationFailed(true),

    /** 需要写入文字，但无障碍不可用，或按当前观察找不到唯一可编辑节点。 */
    InputChannelUnavailable(false),
}
