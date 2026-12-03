package com.autodroid.assistant.ui

import com.autodroid.assistant.R
import com.autodroid.assistant.probe.A11yConfirmationState
import com.autodroid.assistant.probe.DeviceStatus

/** 检查清单上的三行文案资源。 */
data class StatusText(
    /** root 那一行。 */
    val root: Int,
    /** SELinux 那一行。 */
    val selinux: Int,
    /** 无障碍确认那一行。 */
    val a11y: Int,
    /** 说明。设备可用时没有说明。 */
    val description: Int?,
    /** 说明里的格式参数。无 root 时放入包名。 */
    val descriptionArg: String? = null,
    /** 无障碍说明。只在 root 可用且未确认或确认失败时出现。 */
    val a11yDescription: Int? = null,
)

/**
 * 把设备状态和无障碍确认状态映射成字符串资源。
 * 无 root 的说明需要包名；root 不可用或 SELinux 不对时无障碍说明留空，
 * 否则会和「助手不可用」自相矛盾。行值仍按文件状态显示。
 */
fun statusTexts(
    status: DeviceStatus,
    a11y: A11yConfirmationState,
    packageName: String,
): StatusText {
    val a11yRow = when (a11y) {
        A11yConfirmationState.Unconfirmed -> R.string.a11y_state_unconfirmed
        A11yConfirmationState.Confirmed -> R.string.a11y_state_confirmed
        A11yConfirmationState.Failed -> R.string.a11y_state_failed
    }
    val a11yDescription = if (status == DeviceStatus.Available) {
        when (a11y) {
            A11yConfirmationState.Unconfirmed -> R.string.a11y_unconfirmed_message
            A11yConfirmationState.Failed -> R.string.a11y_failed_message
            A11yConfirmationState.Confirmed -> null
        }
    } else {
        null
    }
    return when (status) {
        DeviceStatus.Checking -> StatusText(
            root = R.string.status_checking,
            selinux = R.string.status_unchecked,
            a11y = a11yRow,
            description = R.string.status_checking_description,
            a11yDescription = a11yDescription,
        )

        DeviceStatus.Available -> StatusText(
            root = R.string.status_available,
            selinux = R.string.status_enforcing,
            a11y = a11yRow,
            description = null,
            a11yDescription = a11yDescription,
        )

        DeviceStatus.NoRoot -> StatusText(
            root = R.string.status_unavailable,
            selinux = R.string.status_unchecked,
            a11y = a11yRow,
            description = R.string.no_root_message,
            descriptionArg = packageName,
            a11yDescription = a11yDescription,
        )

        DeviceStatus.SelinuxNotEnforcing -> StatusText(
            root = R.string.status_available,
            selinux = R.string.status_unavailable,
            a11y = a11yRow,
            description = R.string.selinux_not_enforcing_message,
            a11yDescription = a11yDescription,
        )
    }
}
