package com.autodroid.assistant.probe

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 第 2 项的结果。包名和节点数只用于本机核对，不写文件。 */
data class LauncherReadResult(
    val passed: Boolean,
    val packageName: String?,
    val visibleNodeCount: Int,
)

/**
 * 三项确认的设备操作。实现不向调用方抛异常（取消除外），失败返回失败结果，
 * 这样一项出错不会吞掉另外两项的记录。
 */
interface ConfirmationChecks {
    /** 服务是否已连接，开始前和运行中都可能被调用。 */
    fun isReady(): Boolean

    suspend fun coexistsWithScene(): Boolean

    suspend fun readsLauncherNodes(): LauncherReadResult

    suspend fun writesChineseText(): Boolean
}

/** 一次运行的结果。[launcherPackage] 和 [visibleNodeCount] 不落盘。 */
data class A11yRunResult(
    val confirmation: A11yConfirmation,
    val saved: Boolean,
    val launcherPackage: String?,
    val visibleNodeCount: Int,
)

enum class StartResult {
    Started,
    AlreadyRunning,
    ServiceNotConnected,
}

/**
 * 由 Application 持有。只在用户按下按钮时运行一次，运行期间拒绝第二次开始。
 * 顺序固定：第 1 项（开始）→ 第 3 项 → 第 2 项 → 第 1 项（结束）。
 * 第 3 项要在本应用前台做，第 2 项会回到桌面，所以第 3 项排在第 2 项之前。
 */
class A11yConfirmationRunner(
    private val checks: ConfirmationChecks,
    private val store: A11yConfirmationStore,
    private val scope: CoroutineScope,
) {

    /** 只成功一次的标志，和第二项状态流分开，避免 launch 还没跑起来时重复进入。 */
    private val busy = AtomicBoolean(false)

    private val _running = MutableStateFlow(false)

    /** 一次确认是否正在进行。页面按钮按它切换文案和禁用。 */
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _lastRun = MutableStateFlow<A11yRunResult?>(null)

    /** 最近一次运行结果。进程被杀后清空；界面只读它。 */
    val lastRun: StateFlow<A11yRunResult?> = _lastRun.asStateFlow()

    /** 服务没连接时不启动、不写文件；已经有一次在跑时返回 [StartResult.AlreadyRunning]。 */
    fun start(): StartResult {
        if (!checks.isReady()) return StartResult.ServiceNotConnected
        if (!busy.compareAndSet(false, true)) return StartResult.AlreadyRunning
        _running.value = true
        scope.launch {
            try {
                _lastRun.value = run()
            } finally {
                // 服务中途断开时 run() 会提前返回 null，这里仍要复位。
                busy.set(false)
                _running.value = false
            }
        }
        return StartResult.Started
    }

    /**
     * 跑完三项再保存。开始前服务没连接返回 null，不写文件。
     * 第 1 项取开始和结束两次的与；任一项失败也照常生成完整记录。
     */
    suspend fun run(): A11yRunResult? {
        if (!checks.isReady()) return null
        val coexistsAtStart = checks.coexistsWithScene()
        val writes = checks.writesChineseText()
        val launcher = checks.readsLauncherNodes()
        val coexistsAtEnd = checks.coexistsWithScene()
        val record = store.newConfirmation(
            coexistsWithScene = coexistsAtStart && coexistsAtEnd,
            readsLauncherNodes = launcher.passed,
            writesChineseText = writes,
        )
        val saved = store.save(record)
        return A11yRunResult(
            confirmation = record,
            saved = saved,
            launcherPackage = launcher.packageName,
            visibleNodeCount = launcher.visibleNodeCount,
        )
    }
}
