package com.autodroid.assistant.exec

/**
 * 一条已验证命令。commandLine 可以是带命名占位符的整行模板，例如 `input tap {x} {y}`；
 * 占位符只接受整数、清单内的包名和校验过的组件，避免任意字符串进入 shell。
 */
data class VerifiedCommand(
    val id: String,
    val commandLine: String,
    val verifiedBuild: String,
    val allowsEmptyStdout: Boolean = false,
) {

    /**
     * 把占位符换成实际值。缺参数、多参数、类型不对或渲染后仍残留花括号都抛
     * [IllegalArgumentException]，调用方不把这一行交给 shell。
     */
    fun render(values: Map<String, Any>): String {
        val names = PLACEHOLDER.findAll(commandLine).map { it.groupValues[1] }.toSet()
        require(names == values.keys) {
            "placeholder mismatch for $id: expected=$names actual=${values.keys}"
        }
        var line = commandLine
        for (name in names) {
            line = line.replace("{$name}", renderValue(values.getValue(name)))
        }
        require(!line.contains('{') && !line.contains('}')) {
            "unrendered placeholder in $id"
        }
        return line
    }

    private fun renderValue(value: Any): String {
        return when (value) {
            is Int -> value.toString()
            is String -> {
                // 包名只认清单原字符串，组件必须整串通过解析器的形状校验。
                require(!value.contains('\n')) { "multiline value for $id" }
                if (value in VerifiedApps.packages) {
                    value
                } else {
                    val component = parseResolvedComponent(value)
                    require(component != null && component == value.trim()) {
                        "not a verified package or component for $id"
                    }
                    component
                }
            }
            else -> throw IllegalArgumentException("unsupported value type for $id")
        }
    }

    private companion object {
        // Android 的 ICU 正则不接受单个转义的 `{`，花括号放进字符类。
        val PLACEHOLDER = Regex("""[{]([A-Za-z0-9_]+)[}]""")
    }
}

/**
 * 命令目录。构建号只在这里出现一次，每条记录保留自己的 verifiedBuild 供执行器二次核对。
 * 生产代码只有 CommandExecutor 读它；命令字符串只应出现在本文件。
 */
internal object VerifiedCommands {

    /** 目录里所有整行只在这台设备的这个构建上验证过。 */
    const val VERIFIED_BUILD = "CP3A.261005.005"

    val pressHome = command("press_home", "input keyevent KEYCODE_HOME", allowsEmpty = true)
    val pressBack = command("press_back", "input keyevent KEYCODE_BACK", allowsEmpty = true)
    val pressRecents = command("press_recents", "input keyevent KEYCODE_APP_SWITCH", allowsEmpty = true)
    val pressEnter = command("press_enter", "input keyevent KEYCODE_ENTER", allowsEmpty = true)

    val tap = command("tap", "input tap {x} {y}", allowsEmpty = true)
    val swipe = command(
        "swipe",
        "input swipe {x1} {y1} {x2} {y2} {durationMs}",
        allowsEmpty = true,
    )

    val foregroundPackage = command(
        "foreground_package",
        "dumpsys activity activities | grep -m1 ResumedActivity",
    )
    val resolveActivity = command(
        "resolve_activity",
        "cmd package resolve-activity --brief {package}",
    )
    val startActivity = command("start_activity", "am start -W -n {component}")
    val openSettings = command(
        "open_settings",
        "am start -W -a android.settings.SETTINGS --activity-clear-top",
    )

    val readBrightness = command("read_brightness", "cmd display get-brightness --unit percentage")
    val readBrightnessMode = command(
        "read_brightness_mode",
        "settings get system screen_brightness_mode",
    )
    // 本机构建上写入成功时 stdout 为空，所以必须允许空输出。
    val writeBrightness = command(
        "write_brightness",
        "cmd display set-brightness {value} --unit percentage",
        allowsEmpty = true,
    )

    val readVolume = command("read_volume", "cmd media_session volume --stream 3 --get")
    val writeVolume = command(
        "write_volume",
        "cmd media_session volume --stream 3 --set {value}",
    )

    val all: List<VerifiedCommand> = listOf(
        pressHome,
        pressBack,
        pressRecents,
        pressEnter,
        tap,
        swipe,
        foregroundPackage,
        resolveActivity,
        startActivity,
        openSettings,
        readBrightness,
        readBrightnessMode,
        writeBrightness,
        readVolume,
        writeVolume,
    )

    /** 整串相等比较，不做前缀或版本区间。 */
    fun isBuildVerified(actual: String): Boolean = actual == VERIFIED_BUILD

    private fun command(id: String, line: String, allowsEmpty: Boolean = false) =
        VerifiedCommand(
            id = id,
            commandLine = line,
            verifiedBuild = VERIFIED_BUILD,
            allowsEmptyStdout = allowsEmpty,
        )
}
