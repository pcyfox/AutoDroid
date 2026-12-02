package com.autodroid.assistant.ui

import com.autodroid.assistant.R
import com.autodroid.assistant.probe.DeviceStatus

data class StatusText(
    val root: Int,
    val selinux: Int,
    val description: Int?,
    val descriptionArg: String? = null,
)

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
