package com.autodroid.assistant.exec

import kotlin.math.roundToInt

/**
 * 把一次命令结果按目录规则判成成败。null 表示成功。
 * 超时优先于退出码；stdout 全空白按空处理，stderr 不参与判定。
 */
fun commandError(result: ShellResult, allowsEmptyStdout: Boolean): ExecError? {
    if (result.timedOut) return ExecError.CommandTimeout
    if (result.exitCode != 0) return ExecError.CommandFailed
    if (result.stdout.trim().isEmpty()) {
        return if (allowsEmptyStdout) null else ExecError.CommandFailed
    }
    return null
}

/** 自动亮度开关。设置键返回的 `0` / `1` 以外的文本都解析不出来。 */
enum class BrightnessMode { Off, On }

/** 媒体音量的当前值和运行时读到的合法范围。 */
data class VolumeLevel(val current: Int, val minimum: Int, val maximum: Int)

/** 只认 `ActivityRecord{... u<用户号> <包名>/<组件> ...}` 里的包名，不看行首前缀。 */
private val ACTIVITY_RECORD = Regex("""ActivityRecord[{][^}]*\s+u\d+\s+([A-Za-z0-9_.]+)/""")

/** 合法包名：至少两段，每段只含字母、数字、下划线。 */
private val PACKAGE_NAME = Regex("""[A-Za-z0-9_]+(\.[A-Za-z0-9_]+)+""")

/** `resolve-activity --brief` 输出里 `<包名>/<组件>` 的整行；组件可以是简写。 */
private val COMPONENT_LINE = Regex("""([A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)+)/((?:\.?[A-Za-z0-9_$]+(?:\.[A-Za-z0-9_$]+)*))""")

private val VOLUME_RANGE = Regex("""volume is (\d+) in range \[(\d+)\.\.(\d+)]""")

/**
 * 取第一处 `ActivityRecord` 的包名。
 * `topResumedActivity=null`、`mCurrentFocus` 行、锁屏和通知栏都匹配不到，返回 null。
 */
fun parseForegroundPackage(stdout: String): String? =
    ACTIVITY_RECORD.findAll(stdout)
        .map { it.groupValues[1] }
        .firstOrNull { PACKAGE_NAME.matches(it) }

/** 亮度百分比读数的 float 四舍五入成 0–100。 */
fun parseBrightnessPercent(stdout: String): Int? {
    val value = stdout.trim().toFloatOrNull() ?: return null
    if (!value.isFinite()) return null
    val percent = value.roundToInt()
    return if (percent in 0..100) percent else null
}

/** `0` 表示自动亮度关闭，`1` 表示开启；`null` 或其他文本都是未知。 */
fun parseBrightnessMode(stdout: String): BrightnessMode? = when (stdout.trim()) {
    "0" -> BrightnessMode.Off
    "1" -> BrightnessMode.On
    else -> null
}

/**
 * 在整段 stdout 里找最后一处 `range [a..b]`，不假设它落在第一行或最后一行。
 * 范围只有一个值也算合法；当前值越界或上下限颠倒返回 null。
 */
fun parseVolume(stdout: String): VolumeLevel? {
    val match = VOLUME_RANGE.findAll(stdout).lastOrNull() ?: return null
    val values = match.groupValues
    val current = values[1].toIntOrNull() ?: return null
    val minimum = values[2].toIntOrNull() ?: return null
    val maximum = values[3].toIntOrNull() ?: return null
    if (minimum > maximum) return null
    if (current !in minimum..maximum) return null
    return VolumeLevel(current, minimum, maximum)
}

/** 取输出里第一条完整的 `<包名>/<组件>` 行；`No activity found` 返回 null。 */
fun parseResolvedComponent(stdout: String): String? =
    stdout.lineSequence()
        .map { it.trim() }
        .firstOrNull { COMPONENT_LINE.matches(it) }
