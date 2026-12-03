package com.autodroid.assistant.task

/** 任务状态。与架构 API 段逐字一致，十个值一次定义；第一档只走其中八个。 */
enum class TaskState {
    Idle,
    CheckingDevice,
    ExecutingLocalSkill,
    Observing,
    RequestingModel,
    ExecutingTool,
    Stopping,
    Stopped,
    Completed,
    Failed,
}

/** 属于这一次任务的终态。任务编号不在里面，由引擎自己持有。 */
val TaskState.isTerminal: Boolean
    get() = this == TaskState.Stopped || this == TaskState.Completed || this == TaskState.Failed

/** 一次任务的终态和原因。完成时 [reason] 为 null。 */
data class TaskTerminal(val state: TaskState, val reason: StopReason?)
