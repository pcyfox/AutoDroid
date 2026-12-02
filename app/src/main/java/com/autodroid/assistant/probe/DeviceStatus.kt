package com.autodroid.assistant.probe

/** 主界面设备检查的四种结果。 */
sealed interface DeviceStatus {
    /** 正在建 shell，或还在等 getenforce。 */
    data object Checking : DeviceStatus

    /** 已拿到 root，且 SELinux 是 Enforcing。 */
    data object Available : DeviceStatus

    /** 没有拿到 root shell。 */
    data object NoRoot : DeviceStatus

    /** 拿到了 root，但没能确认 SELinux 是 Enforcing。 */
    data object SelinuxNotEnforcing : DeviceStatus
}
