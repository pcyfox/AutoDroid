package com.autodroid.assistant.ui

import com.autodroid.assistant.R
import com.autodroid.assistant.task.TaskState

/** 状态到界面中文文案的映射。原因仍显示枚举名，和日志同一套词。 */
fun taskStateText(state: TaskState): Int = when (state) {
    TaskState.Idle -> R.string.task_state_idle
    TaskState.CheckingDevice -> R.string.task_state_checking_device
    TaskState.ExecutingLocalSkill -> R.string.task_state_executing_local_skill
    TaskState.Observing -> R.string.task_state_observing
    TaskState.RequestingModel -> R.string.task_state_requesting_model
    TaskState.ExecutingTool -> R.string.task_state_executing_tool
    TaskState.Stopping -> R.string.task_state_stopping
    TaskState.Stopped -> R.string.task_state_stopped
    TaskState.Completed -> R.string.task_state_completed
    TaskState.Failed -> R.string.task_state_failed
}

/** 任务正在占用引擎，包括正在停止。这几个状态下不允许开始第二个任务。 */
fun isTaskBusy(state: TaskState): Boolean = when (state) {
    TaskState.CheckingDevice,
    TaskState.ExecutingLocalSkill,
    TaskState.Observing,
    TaskState.RequestingModel,
    TaskState.ExecutingTool,
    TaskState.Stopping,
    -> true

    TaskState.Idle,
    TaskState.Stopped,
    TaskState.Completed,
    TaskState.Failed,
    -> false
}
