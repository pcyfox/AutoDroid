package com.autodroid.assistant.ui

import com.autodroid.assistant.R
import com.autodroid.assistant.probe.DeviceStatus

/** 检查清单上的三行文案资源。 */
data class StatusText(
    /** root 那一行。 */
    val root: Int,
    /** SELinux 那一行。 */
    val selinux: Int,
    /** 说明。设备可用时没有说明。 */
    val description: Int?,
    /** 说明里的格式参数。无 root 时放入包名。 */
    val descriptionArg: String? = null,
)

/** 把设备状态映射成字符串资源。无 root 的说明需要包名，用来指出该授权哪个应用。 */
fun statusTexts(status: DeviceStatus, packageName: String): StatusText = when (status) {
    DeviceStatus.Checking -> StatusText(
        root = R.string.status_checking,
        selinux = R.string.status_unchecked,
        description = R.string.status_checking_description,
    )

    DeviceStatus.Available -> StatusText(
        root = R.string.status_available,
        selinux = R.string.status_enforcing,
        description = null,
    )

    DeviceStatus.NoRoot -> StatusText(
        root = R.string.status_unavailable,
        selinux = R.string.status_unchecked,
        description = R.string.no_root_message,
        descriptionArg = packageName,
    )

    DeviceStatus.SelinuxNotEnforcing -> StatusText(
        root = R.string.status_available,
        selinux = R.string.status_unavailable,
        description = R.string.selinux_not_enforcing_message,
    )
}
