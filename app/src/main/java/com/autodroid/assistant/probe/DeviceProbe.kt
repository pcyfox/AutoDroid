package com.autodroid.assistant.probe

import com.autodroid.assistant.exec.ShellRunner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 启动时检查一次 root 和 SELinux。
 * 结果放在 [status] 里，界面只订阅，不自己再查。
 */
class DeviceProbe(private val shell: ShellRunner) {

    private val _status = MutableStateFlow<DeviceStatus>(DeviceStatus.Checking)

    /** 最近一次检查的结果。刚创建时是正在检查。 */
    val status: StateFlow<DeviceStatus> = _status.asStateFlow()

    /**
     * 先确认 root，再执行 getenforce。
     * 命令正常结束，且输出去掉空白后正好是 Enforcing，才算可用。
     */
    suspend fun check(): DeviceStatus {
        val nextStatus = if (!shell.ensureRootShell()) {
            DeviceStatus.NoRoot
        } else {
            val result = shell.exec("getenforce")
            val isEnforcing = result.exitCode == 0 &&
                !result.timedOut &&
                !result.cancelled &&
                result.stdout.trim() == "Enforcing"
            if (isEnforcing) DeviceStatus.Available else DeviceStatus.SelinuxNotEnforcing
        }
        _status.value = nextStatus
        return nextStatus
    }
}
