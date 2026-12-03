package com.autodroid.assistant.exec

/**
 * 允许按下的四个按键。模型或其他调用方给的字符串在网关层转成枚举，未知值到不了这里。
 * [logName] 是操作日志 `arg` 字段的固定说法。
 */
enum class PressKey(val logName: String) {
    Home("home"),
    Back("back"),
    Recents("recents"),
    Enter("enter"),
}
