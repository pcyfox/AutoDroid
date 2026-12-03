package com.autodroid.assistant.exec

import com.autodroid.assistant.perception.ObservationStore

/** 执行器结果。错误不带停止原因，`exec` 不依赖 `task`，映射留给 PR7 / PR13。 */
sealed interface ExecResult<out T> {
    data class Success<T>(val value: T) : ExecResult<T>

    /** 构建号与命令目录不符，没有提交任何命令。 */
    data object BuildMismatch : ExecResult<Nothing>

    data class Failure(val error: ExecError) : ExecResult<Nothing>

    /** shell 在等待期间退出或被停止路径关掉。 */
    data object Cancelled : ExecResult<Nothing>
}

/** 设备侧拒绝和命令失败的类别。 */
enum class ExecError {
    /** 编号不属于调用方期望的观察，或不在当前观察里。 */
    NodeIdExpired,

    /** 沿父编号找不到可点击节点，或父链断裂、成环。 */
    TargetNotClickable,

    /** 目标可点击节点的 bounds 宽或高不大于 0。 */
    EmptyBounds,

    /** 点击前读不到前台包。 */
    ForegroundUnavailable,

    /** 前台包与目标节点包名不一致，或目标节点没有包名。 */
    ForegroundMismatch,

    /** 包不在已验证清单，或解析不出启动组件。 */
    AppNotVerified,

    /** 自动亮度开着，拒绝写亮度。 */
    AutoBrightnessOn,

    /** 亮度值不在 0–100。 */
    BrightnessOutOfRange,

    /** 自动亮度设置键读不出 `0` / `1`。 */
    BrightnessModeUnavailable,

    /** 亮度读数不是 0–100 的有限数。 */
    BrightnessReadInvalid,

    /** 音量值不在运行时读到的范围内。 */
    VolumeOutOfRange,

    /** 媒体音量范围解析失败。 */
    VolumeRangeUnavailable,

    /** `swipe` 的坐标或时长非法。 */
    InvalidArgument,

    /** 退出码非 0，或按目录规则不允许空 stdout 却为空。 */
    CommandFailed,

    /** 单条命令超过 `RootShell` 的 15 秒。 */
    CommandTimeout,

    /** 目标节点在观察里不是 `editable`，不写入。 */
    TargetNotEditable,

    /** 无障碍通道不可用，或按观察里的 resource-id、bounds、text 找不回唯一节点。 */
    InputChannelUnavailable,

    /** 动作被接受，但刷新后读回的文本与请求不一致。 */
    TextWriteMismatch,
}

/**
 * 已验证命令的执行入口。每个入口先核对构建号，再发命令。
 * 只消费 PR4 的观察类型，不写日志、不做停止计数、不建工具网关。
 */
class CommandExecutor(
    private val shell: ShellRunner,
    private val build: String,
) {

    /** 按键入口只接受枚举，命令字符串从目录取。 */
    suspend fun pressKey(key: PressKey): ExecResult<Unit> {
        if (!buildAllowed()) return ExecResult.BuildMismatch
        val record = when (key) {
            PressKey.Home -> VerifiedCommands.pressHome
            PressKey.Back -> VerifiedCommands.pressBack
            PressKey.Recents -> VerifiedCommands.pressRecents
            PressKey.Enter -> VerifiedCommands.pressEnter
        }
        return run(record).toUnit()
    }

    /**
     * 按编号点击。代次检查在解析之前：即使新观察里恰好有同号节点，旧代次的调用也直接拒绝。
     * 点击前只核对前台包，不做点击后复查，也不重试。
     */
    suspend fun tapNode(
        store: ObservationStore,
        nodeId: Int,
        expectedObservationId: Long,
    ): ExecResult<Unit> {
        if (!buildAllowed()) return ExecResult.BuildMismatch
        if (store.currentObservationId() != expectedObservationId) {
            return ExecResult.Failure(ExecError.NodeIdExpired)
        }
        val target = when (val resolution = resolveTapTarget(nodeId) { store.node(it) }) {
            is TapResolution.Target -> resolution.target
            TapResolution.NodeIdExpired -> return ExecResult.Failure(ExecError.NodeIdExpired)
            TapResolution.NotClickable -> return ExecResult.Failure(ExecError.TargetNotClickable)
            TapResolution.EmptyBounds -> return ExecResult.Failure(ExecError.EmptyBounds)
        }
        // 没有包名就无法核对前台，按不点处理。
        val packageName = target.node.packageName
            ?: return ExecResult.Failure(ExecError.ForegroundMismatch)
        val foreground = when (val read = readForegroundPackage()) {
            is ExecResult.Success -> read.value
            is ExecResult.Failure -> return read
            ExecResult.BuildMismatch -> return ExecResult.BuildMismatch
            ExecResult.Cancelled -> return ExecResult.Cancelled
        }
        if (foreground != packageName) return ExecResult.Failure(ExecError.ForegroundMismatch)
        return run(VerifiedCommands.tap, mapOf("x" to target.x, "y" to target.y)).toUnit()
    }

    /** 执行器入口，不是工具。坐标必须是合法非负像素，时长必须是正整数毫秒。 */
    suspend fun swipe(
        fromX: Int,
        fromY: Int,
        toX: Int,
        toY: Int,
        durationMs: Int,
    ): ExecResult<Unit> {
        if (!buildAllowed()) return ExecResult.BuildMismatch
        if (fromX < 0 || fromY < 0 || toX < 0 || toY < 0 || durationMs <= 0) {
            return ExecResult.Failure(ExecError.InvalidArgument)
        }
        val values = mapOf(
            "x1" to fromX,
            "y1" to fromY,
            "x2" to toX,
            "y2" to toY,
            "durationMs" to durationMs,
        )
        return run(VerifiedCommands.swipe, values).toUnit()
    }

    /** 只启动清单里的包：先解析组件，再按组件名启动，两条命令都成功才算启动。 */
    suspend fun launchApp(packageName: String): ExecResult<Unit> {
        if (!buildAllowed()) return ExecResult.BuildMismatch
        val verified = VerifiedApps.verifiedPackage(packageName)
            ?: return ExecResult.Failure(ExecError.AppNotVerified)

        val resolved = when (val result = run(VerifiedCommands.resolveActivity, mapOf("package" to verified))) {
            is ExecResult.Success -> result.value
            is ExecResult.Failure -> return result
            ExecResult.BuildMismatch -> return ExecResult.BuildMismatch
            ExecResult.Cancelled -> return ExecResult.Cancelled
        }
        val component = parseResolvedComponent(resolved)
            ?: return ExecResult.Failure(ExecError.AppNotVerified)
        if (component.substringBefore('/') != verified) {
            return ExecResult.Failure(ExecError.AppNotVerified)
        }

        return when (val started = run(VerifiedCommands.startActivity, mapOf("component" to component))) {
            is ExecResult.Success ->
                if (started.value.contains(START_OK)) {
                    ExecResult.Success(Unit)
                } else {
                    ExecResult.Failure(ExecError.CommandFailed)
                }
            is ExecResult.Failure -> started
            ExecResult.BuildMismatch -> ExecResult.BuildMismatch
            ExecResult.Cancelled -> ExecResult.Cancelled
        }
    }

    /** 设置首页。启动成功文本必须是 `Status: ok`，不按空输出或任意文本猜。 */
    suspend fun openSettings(): ExecResult<Unit> {
        if (!buildAllowed()) return ExecResult.BuildMismatch
        return when (val result = run(VerifiedCommands.openSettings)) {
            is ExecResult.Success ->
                if (result.value.contains(START_OK)) {
                    ExecResult.Success(Unit)
                } else {
                    ExecResult.Failure(ExecError.CommandFailed)
                }
            is ExecResult.Failure -> result
            ExecResult.BuildMismatch -> ExecResult.BuildMismatch
            ExecResult.Cancelled -> ExecResult.Cancelled
        }
    }

    suspend fun readBrightness(): ExecResult<Int> {
        if (!buildAllowed()) return ExecResult.BuildMismatch
        return when (val result = run(VerifiedCommands.readBrightness)) {
            is ExecResult.Success ->
                parseBrightnessPercent(result.value)
                    ?.let { ExecResult.Success(it) }
                    ?: ExecResult.Failure(ExecError.BrightnessReadInvalid)
            is ExecResult.Failure -> result
            ExecResult.BuildMismatch -> ExecResult.BuildMismatch
            ExecResult.Cancelled -> ExecResult.Cancelled
        }
    }

    suspend fun readBrightnessMode(): ExecResult<BrightnessMode> {
        if (!buildAllowed()) return ExecResult.BuildMismatch
        return when (val result = run(VerifiedCommands.readBrightnessMode)) {
            is ExecResult.Success ->
                parseBrightnessMode(result.value)
                    ?.let { ExecResult.Success(it) }
                    ?: ExecResult.Failure(ExecError.BrightnessModeUnavailable)
            is ExecResult.Failure -> result
            ExecResult.BuildMismatch -> ExecResult.BuildMismatch
            ExecResult.Cancelled -> ExecResult.Cancelled
        }
    }

    /**
     * 先查 0–100，再读自动亮度；自动亮度开着就拒绝，不关闭它。
     * 写入命令成功时 stdout 为空也算成功，不读回、不复查界面。
     */
    suspend fun setBrightness(value: Int): ExecResult<Unit> {
        if (!buildAllowed()) return ExecResult.BuildMismatch
        if (value !in 0..100) return ExecResult.Failure(ExecError.BrightnessOutOfRange)
        when (val mode = readBrightnessMode()) {
            is ExecResult.Success -> if (mode.value == BrightnessMode.On) {
                return ExecResult.Failure(ExecError.AutoBrightnessOn)
            }
            is ExecResult.Failure -> return mode
            ExecResult.BuildMismatch -> return ExecResult.BuildMismatch
            ExecResult.Cancelled -> return ExecResult.Cancelled
        }
        return run(VerifiedCommands.writeBrightness, mapOf("value" to value)).toUnit()
    }

    suspend fun readVolume(): ExecResult<VolumeLevel> {
        if (!buildAllowed()) return ExecResult.BuildMismatch
        return when (val result = run(VerifiedCommands.readVolume)) {
            is ExecResult.Success ->
                parseVolume(result.value)
                    ?.let { ExecResult.Success(it) }
                    ?: ExecResult.Failure(ExecError.VolumeRangeUnavailable)
            is ExecResult.Failure -> result
            ExecResult.BuildMismatch -> ExecResult.BuildMismatch
            ExecResult.Cancelled -> ExecResult.Cancelled
        }
    }

    /** 范围在运行时读，不写死 0–15，也不缓存。越界不写。 */
    suspend fun setVolume(value: Int): ExecResult<Unit> {
        if (!buildAllowed()) return ExecResult.BuildMismatch
        val level = when (val read = readVolume()) {
            is ExecResult.Success -> read.value
            is ExecResult.Failure -> return read
            ExecResult.BuildMismatch -> return ExecResult.BuildMismatch
            ExecResult.Cancelled -> return ExecResult.Cancelled
        }
        if (value !in level.minimum..level.maximum) {
            return ExecResult.Failure(ExecError.VolumeOutOfRange)
        }
        return run(VerifiedCommands.writeVolume, mapOf("value" to value)).toUnit()
    }

    /** 构建号的第一次检查；`run` 里还有每条记录的第二次核对。 */
    private fun buildAllowed(): Boolean = VerifiedCommands.isBuildVerified(build)

    /**
     * 所有入口共用的提交路径：构建号、渲染、执行、判定。
     * `cancelled` 在 `commandError` 之前处理，不记成命令失败；成功时返回 stdout 给调用方解析。
     */
    private suspend fun run(
        record: VerifiedCommand,
        values: Map<String, Any> = emptyMap(),
    ): ExecResult<String> {
        if (!VerifiedCommands.isBuildVerified(build) || record.verifiedBuild != build) {
            return ExecResult.BuildMismatch
        }
        val line = try {
            record.render(values)
        } catch (e: IllegalArgumentException) {
            return ExecResult.Failure(ExecError.InvalidArgument)
        }
        val result = shell.exec(line)
        if (result.cancelled) return ExecResult.Cancelled
        val error = commandError(result, record.allowsEmptyStdout)
        return if (error == null) ExecResult.Success(result.stdout) else ExecResult.Failure(error)
    }

    /** 前台读取不产生动作，任何读取失败都按 ForegroundUnavailable，不单报超时。 */
    private suspend fun readForegroundPackage(): ExecResult<String> =
        when (val result = run(VerifiedCommands.foregroundPackage)) {
            is ExecResult.Success ->
                parseForegroundPackage(result.value)
                    ?.let { ExecResult.Success(it) }
                    ?: ExecResult.Failure(ExecError.ForegroundUnavailable)
            is ExecResult.Failure -> ExecResult.Failure(ExecError.ForegroundUnavailable)
            ExecResult.BuildMismatch -> ExecResult.BuildMismatch
            ExecResult.Cancelled -> ExecResult.Cancelled
        }

    private fun ExecResult<String>.toUnit(): ExecResult<Unit> = when (this) {
        is ExecResult.Success -> ExecResult.Success(Unit)
        is ExecResult.Failure -> this
        ExecResult.BuildMismatch -> ExecResult.BuildMismatch
        ExecResult.Cancelled -> ExecResult.Cancelled
    }

    private companion object {
        /** 启动成功时输出里一定有这一行。 */
        const val START_OK = "Status: ok"
    }
}
