package com.autodroid.assistant.probe

sealed interface DeviceStatus {
    data object Checking : DeviceStatus
    data object Available : DeviceStatus
    data object NoRoot : DeviceStatus
    data object SelinuxNotEnforcing : DeviceStatus
}
