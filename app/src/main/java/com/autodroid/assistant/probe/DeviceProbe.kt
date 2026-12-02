package com.autodroid.assistant.probe

import com.autodroid.assistant.exec.ShellRunner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class DeviceProbe(private val shell: ShellRunner) {

    private val _status = MutableStateFlow<DeviceStatus>(DeviceStatus.Checking)
    val status: StateFlow<DeviceStatus> = _status.asStateFlow()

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
