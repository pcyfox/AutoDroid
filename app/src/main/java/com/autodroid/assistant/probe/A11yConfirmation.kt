package com.autodroid.assistant.probe

import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import org.json.JSONException
import org.json.JSONObject

/** files/a11y/confirmation.json 的一份完整记录。三项全真才算确认通过。 */
data class A11yConfirmation(
    /** 确认时的 android.os.Build.DISPLAY。 */
    val build: String,
    val coexistsWithScene: Boolean,
    val readsLauncherNodes: Boolean,
    val writesChineseText: Boolean,
    /** ISO-8601 带偏移的秒级时间。 */
    val confirmedAt: String,
) {
    val allPassed: Boolean
        get() = coexistsWithScene && readsLauncherNodes && writesChineseText
}

/** 检查清单和确认页共用的三种结果。 */
enum class A11yConfirmationState {
    Unconfirmed,
    Confirmed,
    Failed,
}

/**
 * 五个键齐全、类型正确、时间可解析才返回记录；缺一个键或类型不对整份无效。
 * 多出来的键忽略。
 */
fun parseConfirmation(text: String?): A11yConfirmation? {
    if (text.isNullOrBlank()) return null
    val json = try {
        JSONObject(text)
    } catch (e: JSONException) {
        return null
    }
    val build = json.opt("build") as? String ?: return null
    val coexists = json.opt("coexistsWithScene") as? Boolean ?: return null
    val launcher = json.opt("readsLauncherNodes") as? Boolean ?: return null
    val writes = json.opt("writesChineseText") as? Boolean ?: return null
    val confirmedAt = json.opt("confirmedAt") as? String ?: return null
    try {
        OffsetDateTime.parse(confirmedAt)
    } catch (e: DateTimeParseException) {
        return null
    }
    return A11yConfirmation(build, coexists, launcher, writes, confirmedAt)
}

/**
 * 构建号比较在布尔值之前：构建号不符时，即使三项都是真也按未确认处理。
 * 文件缺失、损坏或读失败都按未确认，不删文件。
 */
fun confirmationState(text: String?, build: String): A11yConfirmationState =
    stateFor(parseConfirmation(text), build)

/** 已解析记录的判定，供 store 在内存里复用，不必再解析一次。 */
internal fun stateFor(
    record: A11yConfirmation?,
    build: String,
): A11yConfirmationState = when {
    record == null -> A11yConfirmationState.Unconfirmed
    record.build != build -> A11yConfirmationState.Unconfirmed
    record.allPassed -> A11yConfirmationState.Confirmed
    else -> A11yConfirmationState.Failed
}

/** 只写这五个键，UTF-8 由调用方决定。 */
fun encodeConfirmation(record: A11yConfirmation): String = JSONObject()
    .put("build", record.build)
    .put("coexistsWithScene", record.coexistsWithScene)
    .put("readsLauncherNodes", record.readsLauncherNodes)
    .put("writesChineseText", record.writesChineseText)
    .put("confirmedAt", record.confirmedAt)
    .toString()
