package com.autodroid.assistant.ui

import com.autodroid.assistant.R
import com.autodroid.assistant.data.ApiKeyState
import com.autodroid.assistant.probe.A11yConfirmationState
import com.autodroid.assistant.probe.DeviceStatus

/** 检查清单上的五行文案资源。 */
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
    /** API 密钥那一行。 */
    val apiKey: Int = 0,
    /** 密钥说明。只在设备可用且未保存时出现。 */
    val apiKeyDescription: Int? = null,
    /** 已验证应用那一行。 */
    val verifiedApps: Int = 0,
    /** 已验证应用数量，作为行值的格式参数。 */
    val verifiedAppsArg: Int = 0,
    /** 已验证应用说明。只在设备可用且清单为空时出现。 */
    val verifiedAppsDescription: Int? = null,
)

/**
 * 把设备状态、无障碍确认、密钥状态和已验证应用数量映射成字符串资源。
 * 无 root 的说明需要包名；设备不可用或检查中时密钥和应用的说明留空，
 * 否则会和「助手不可用」自相矛盾。行值和数量仍按各自状态显示。
 */
fun statusTexts(
    status: DeviceStatus,
    a11y: A11yConfirmationState,
    key: ApiKeyState,
    verifiedAppCount: Int,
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
    val apiKeyRow = when (key) {
        ApiKeyState.Saved -> R.string.status_saved
        ApiKeyState.NotSaved -> R.string.status_not_saved
    }
    val apiKeyDescription = if (status == DeviceStatus.Available && key == ApiKeyState.NotSaved) {
        R.string.api_key_missing_message
    } else {
        null
    }
    val verifiedAppsDescription = if (status == DeviceStatus.Available && verifiedAppCount == 0) {
        R.string.verified_apps_missing_message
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
            apiKey = apiKeyRow,
            apiKeyDescription = apiKeyDescription,
            verifiedApps = R.string.status_apps_count,
            verifiedAppsArg = verifiedAppCount,
            verifiedAppsDescription = verifiedAppsDescription,
        )

        DeviceStatus.Available -> StatusText(
            root = R.string.status_available,
            selinux = R.string.status_enforcing,
            a11y = a11yRow,
            description = null,
            a11yDescription = a11yDescription,
            apiKey = apiKeyRow,
            apiKeyDescription = apiKeyDescription,
            verifiedApps = R.string.status_apps_count,
            verifiedAppsArg = verifiedAppCount,
            verifiedAppsDescription = verifiedAppsDescription,
        )

        DeviceStatus.NoRoot -> StatusText(
            root = R.string.status_unavailable,
            selinux = R.string.status_unchecked,
            a11y = a11yRow,
            description = R.string.no_root_message,
            descriptionArg = packageName,
            a11yDescription = a11yDescription,
            apiKey = apiKeyRow,
            apiKeyDescription = apiKeyDescription,
            verifiedApps = R.string.status_apps_count,
            verifiedAppsArg = verifiedAppCount,
            verifiedAppsDescription = verifiedAppsDescription,
        )

        DeviceStatus.SelinuxNotEnforcing -> StatusText(
            root = R.string.status_available,
            selinux = R.string.status_unavailable,
            a11y = a11yRow,
            description = R.string.selinux_not_enforcing_message,
            a11yDescription = a11yDescription,
            apiKey = apiKeyRow,
            apiKeyDescription = apiKeyDescription,
            verifiedApps = R.string.status_apps_count,
            verifiedAppsArg = verifiedAppCount,
            verifiedAppsDescription = verifiedAppsDescription,
        )
    }
}
