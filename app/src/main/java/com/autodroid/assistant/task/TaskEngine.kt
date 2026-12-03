package com.autodroid.assistant.task

import com.autodroid.assistant.exec.CommandExecutor
import com.autodroid.assistant.exec.ExecError
import com.autodroid.assistant.exec.ExecResult
import com.autodroid.assistant.exec.ShellRunner
import com.autodroid.assistant.exec.VerifiedCommands
import com.autodroid.assistant.log.LogEvent
import com.autodroid.assistant.log.LogSink
import com.autodroid.assistant.perception.DumpResult
import com.autodroid.assistant.perception.ObservationStore
import com.autodroid.assistant.perception.ScreenDumper
import com.autodroid.assistant.perception.structureFingerprint
import com.autodroid.assistant.probe.DeviceProbe
import com.autodroid.assistant.probe.DeviceStatus
import com.autodroid.assistant.safety.SafetyGate
import com.autodroid.assistant.safety.SafetyVerdict
import com.autodroid.assistant.safety.withoutNotificationText
import com.autodroid.assistant.skill.LocalProcedure
import com.autodroid.assistant.skill.OpenWlan
import com.autodroid.assistant.skill.PhraseEntry
import com.autodroid.assistant.skill.ProcedureStep
import com.autodroid.assistant.skill.SLOT
import com.autodroid.assistant.skill.VerifiedPhrases
import com.autodroid.assistant.skill.matchPhrase
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/** 任务页和设置页显示的三项计数，就是日志里那几行的计数。 */
data class TaskProgress(
    val observations: Int,
    val actions: Int,
    val lastDumpMs: Long?,
)

/**
 * 第一档任务引擎。由 Application 持有，状态机在单线程 task 调度器上跑。
 * 同一时间只有一个任务：接受时用一次 CAS 占住，终态时释放。
 * 停止只进入 Stopped，停止原因先写、终态行只写一行。
 */
class TaskEngine(
    private val scope: CoroutineScope,
    private val probe: DeviceProbe,
    private val build: String,
    private val dumper: ScreenDumper,
    private val store: ObservationStore,
    private val executor: CommandExecutor,
    private val phrases: VerifiedPhrases,
    private val stopController: StopController,
    private val log: LogSink,
    private val shell: ShellRunner,
    private val taskDispatcher: CoroutineDispatcher,
    private val stopDispatcher: CoroutineDispatcher,
    private val ioDispatcher: CoroutineDispatcher,
    private val newBudget: () -> TaskBudget = { TaskBudget() },
) {

    private val safety = SafetyGate()

    private val _state = MutableStateFlow(TaskState.Idle)

    /** 当前状态。终态一直保留到下一次任务开始。 */
    val state: StateFlow<TaskState> = _state.asStateFlow()

    private val _lastTerminal = MutableStateFlow<TaskTerminal?>(null)

    /** 上一次任务的终态，新任务接受时清空。旋转后靠它恢复显示。 */
    val lastTerminal: StateFlow<TaskTerminal?> = _lastTerminal.asStateFlow()

    private val _progress = MutableStateFlow(TaskProgress(0, 0, null))

    /** 当前任务的观察数、动作数和最近一次 dump 毫秒。 */
    val progress: StateFlow<TaskProgress> = _progress.asStateFlow()

    /** 是否已有一个任务占住。终态写入后由任务作业释放。 */
    private val running = AtomicBoolean(false)

    /** 只成功一次的终态写入。停止作业和任务循环共用。 */
    private val terminalWritten = AtomicBoolean(false)

    /** 保护「停止中」和终态写入的标志与状态顺序，避免终态之后又被写回停止中。 */
    private val stateLock = Any()

    private val taskNumber = AtomicInteger(0)

    /** 进程内递增的任务序号，进程重启后从 1 开始。 */
    val currentTaskNumber: Int get() = taskNumber.get()

    /** 本档只注册 OpenWlan。PR13 的云端入口不在这里。 */
    private val procedureFactories: Map<String, () -> LocalProcedure> = mapOf(
        OpenWlan.NAME to { OpenWlan() },
    )

    /** 按说法发起任务；未命中本地说法时以 ApiKeyMissing 停止，句子不离开手机。 */
    suspend fun start(request: TaskRequest): TaskTerminal? = runOrReject(request.phrase, null)

    /** 按过程名直接跑，不经过说法匹配。过程名不认识时返回 null，不占任务。 */
    suspend fun startProcedure(name: String): TaskTerminal? {
        if (name !in procedureFactories) return null
        return runOrReject(null, name)
    }

    /** 任务页和设置页显示的可运行说法：不含槽、过程已注册。 */
    suspend fun runnablePhrases(): List<PhraseEntry> = withContext(ioDispatcher) {
        phrases.load().filter { entry ->
            !entry.phrase.contains(SLOT) && entry.procedure in procedureFactories
        }
    }

    /**
     * 主线程调用。已有任务或正在停止时直接拒绝。
     * 停止原因和标志先在调用线程写，关 shell 和终态写入各自投递到专用调度器。
     */
    fun stop(reason: StopReason) {
        val current = _state.value
        if (current == TaskState.Idle || current.isTerminal) return
        if (terminalWritten.get()) return
        // 第一次请求生效；重复点击只返回 false。
        if (!stopController.request(reason)) return
        // 停止中必须出现在已停止之前，而且要先于关 shell：循环被 close 唤醒后会立刻写终态。
        synchronized(stateLock) {
            if (terminalWritten.get()) return
            _state.value = TaskState.Stopping
        }
        scope.launch(stopDispatcher) { shell.close() }
        val number = taskNumber.get()
        scope.launch(taskDispatcher) {
            // 任务已经换成新序号时，这个停止作业属于上一次任务。
            if (taskNumber.get() != number) return@launch
            if (terminalWritten.get()) return@launch
            terminate(TaskState.Stopped, reason)
        }
    }

    /** 接受检查、占住任务、发布「检查设备」，然后交给 task 调度器跑。 */
    private suspend fun runOrReject(phrase: String?, procedureName: String?): TaskTerminal? {
        if (!running.compareAndSet(false, true)) return null
        stopController.clear()
        terminalWritten.set(false)
        _lastTerminal.value = null
        _progress.value = TaskProgress(0, 0, null)
        taskNumber.incrementAndGet()
        _state.value = TaskState.CheckingDevice
        return scope.async(taskDispatcher) {
            runTask(phrase, procedureName)
        }.await()
    }

    /**
     * 任务主体。任何终态都只走 [terminate]；终态之后的状态写入全部变成空操作。
     * 每一步边界先看停止标志，迟到的 dump、超时和失败结果都被丢弃。
     */
    private suspend fun runTask(phrase: String?, procedureName: String?): TaskTerminal? {
        try {
            terminateIfStopped()?.let { return it }

            val status = probe.check()
            terminateIfStopped()?.let { return it }
            when (status) {
                DeviceStatus.NoRoot -> return terminate(TaskState.Failed, StopReason.NoRoot)
                DeviceStatus.SelinuxNotEnforcing ->
                    return terminate(TaskState.Failed, StopReason.SelinuxNotEnforcing)
                DeviceStatus.Checking, DeviceStatus.Available -> Unit
            }
            // 构建号的第二道在每条命令的执行器里；这里先挡住旧命令和旧说法。
            if (!VerifiedCommands.isBuildVerified(build)) {
                return terminate(TaskState.Stopped, StopReason.BuildMismatch)
            }

            val procedure = resolveProcedure(phrase, procedureName)
                ?: return terminate(TaskState.Stopped, StopReason.ApiKeyMissing)

            val budget = newBudget()
            var previousFingerprint: String? = null

            while (true) {
                terminateIfStopped()?.let { return it }
                if (!budget.canObserve()) {
                    return terminate(TaskState.Stopped, StopReason.ObservationLimit)
                }
                publish(TaskState.Observing)

                // 读取之前先记下这次失败该按收尾读失败还是普通 dump 失败处理。
                val confirming = procedure.isConfirming()
                val dumpStart = System.nanoTime()
                val dump = dumper.read()
                val dumpMs = elapsedMs(dumpStart)

                when (dump) {
                    DumpResult.Failed -> return dumpFailure(confirming)
                    DumpResult.Cancelled -> {
                        terminateIfStopped()?.let { return it }
                        return dumpFailure(confirming)
                    }

                    is DumpResult.Success -> {
                        val observation = dump.observation
                        // 先判定、再去文字、再存储；Deny 也先完成去文字和存储再停止。
                        val verdict = safety.assess(observation)
                        val redacted = observation.withoutNotificationText()
                        store.replace(redacted)
                        if (verdict is SafetyVerdict.Deny) {
                            return terminate(TaskState.Stopped, verdict.reason)
                        }
                        budget.recordObservation()
                        updateProgress(budget, dumpMs)
                        writeLog(LogEvent.Tool(taskNumber.get(), "get_screen", null, dumpMs))

                        val fingerprint = redacted.structureFingerprint()
                        if (previousFingerprint != null && previousFingerprint == fingerprint) {
                            return terminate(TaskState.Stopped, StopReason.NoScreenChange)
                        }
                        previousFingerprint = fingerprint

                        when (val step = procedure.nextStep(redacted)) {
                            ProcedureStep.OpenSettings -> {
                                val limited = actionLimit(budget)
                                if (limited != null) return limited
                                publish(TaskState.ExecutingLocalSkill)
                                val actionStart = System.nanoTime()
                                val result = executor.openSettings()
                                val action = finishAction(
                                    result = result,
                                    tool = "open_settings",
                                    arg = null,
                                    ms = elapsedMs(actionStart),
                                )
                                if (action != null) return action
                                budget.recordAction()
                                updateProgress(budget, dumpMs)
                            }

                            is ProcedureStep.TapNode -> {
                                val limited = actionLimit(budget)
                                if (limited != null) return limited
                                publish(TaskState.ExecutingLocalSkill)
                                val expectedObservationId = store.currentObservationId()
                                    ?: return terminate(TaskState.Stopped, StopReason.NodeIdExpired)
                                val actionStart = System.nanoTime()
                                val result = executor.tapNode(
                                    store,
                                    step.nodeId,
                                    expectedObservationId,
                                )
                                val action = finishAction(
                                    result = result,
                                    tool = "tap_node",
                                    arg = "node:${step.nodeId}",
                                    ms = elapsedMs(actionStart),
                                )
                                if (action != null) return action
                                budget.recordAction()
                                updateProgress(budget, dumpMs)
                            }

                            ProcedureStep.Complete -> {
                                // 收尾观察已写日志，才收录说法。写失败不改变任务结果。
                                phrases.save(PhraseEntry(procedure.phrase, procedure.name))
                                return terminate(TaskState.Completed, null)
                            }

                            ProcedureStep.UnexpectedScreen ->
                                return terminate(TaskState.Stopped, StopReason.ScreenUnclear)
                        }
                    }
                }
            }
        } finally {
            // 作业是 appScope 的独立协程；Activity 取消 await 不会到这里之前放开任务。
            running.set(false)
        }
    }

    /** 按过程名或说法取过程。两个入口都读一次说法文件。 */
    private suspend fun resolveProcedure(
        phrase: String?,
        procedureName: String?,
    ): LocalProcedure? {
        val entries = withContext(ioDispatcher) { phrases.load() }
        if (procedureName != null) return procedureFactories[procedureName]?.invoke()
        val hit = matchPhrase(entries, phrase.orEmpty()) ?: return null
        val factory = procedureFactories[hit.procedure] ?: return null
        return factory()
    }

    /** 收尾读失败带底层 DumpFailed，其他 dump 失败只有 DumpFailed。 */
    private suspend fun dumpFailure(confirming: Boolean): TaskTerminal {
        return if (confirming) {
            terminate(TaskState.Failed, StopReason.TrailingObservationFailed, StopReason.DumpFailed)
        } else {
            terminate(TaskState.Failed, StopReason.DumpFailed)
        }
    }

    /** 动作之前的两个预算检查。动作预算先查，观察额度要留出动作后的复查。 */
    private suspend fun actionLimit(budget: TaskBudget): TaskTerminal? {
        if (!budget.canAct()) return terminate(TaskState.Stopped, StopReason.ActionLimit)
        if (!budget.canObserve()) return terminate(TaskState.Stopped, StopReason.ObservationLimit)
        return null
    }

    /**
     * 成功时写动作行并返回 null；失败按执行器错误映射成终态。
     * Cancelled 先看停止标志，用户停止不记成命令失败。
     */
    private suspend fun finishAction(
        result: ExecResult<Unit>,
        tool: String,
        arg: String?,
        ms: Long,
    ): TaskTerminal? {
        if (result is ExecResult.Cancelled) {
            terminateIfStopped()?.let { return it }
            return terminate(TaskState.Failed, StopReason.CommandFailed)
        }
        val failure = failureOf(result)
        if (failure != null) return terminate(failure.state, failure.reason)
        writeLog(LogEvent.Tool(taskNumber.get(), tool, arg, ms))
        return null
    }

    /** 执行器错误到本档终态的映射。亮度、音量、文字写入的错误本档不会产生，按看不清处理。 */
    private fun failureOf(result: ExecResult<Unit>): ExecFailure? = when (result) {
        is ExecResult.Success -> null
        ExecResult.BuildMismatch -> ExecFailure(TaskState.Stopped, StopReason.BuildMismatch)
        ExecResult.Cancelled -> null
        is ExecResult.Failure -> when (result.error) {
            ExecError.NodeIdExpired,
            ExecError.ForegroundUnavailable,
            ExecError.ForegroundMismatch,
            -> ExecFailure(TaskState.Stopped, StopReason.NodeIdExpired)

            ExecError.CommandTimeout -> ExecFailure(TaskState.Failed, StopReason.CommandTimeout)
            ExecError.CommandFailed -> ExecFailure(TaskState.Failed, StopReason.CommandFailed)
            ExecError.TargetNotClickable,
            ExecError.EmptyBounds,
            ExecError.InvalidArgument,
            ExecError.TargetNotEditable,
            ExecError.TextWriteMismatch,
            -> ExecFailure(TaskState.Stopped, StopReason.ScreenUnclear)

            ExecError.AppNotVerified -> ExecFailure(TaskState.Stopped, StopReason.AppNotVerified)
            ExecError.InputChannelUnavailable ->
                ExecFailure(TaskState.Stopped, StopReason.InputChannelUnavailable)
            ExecError.AutoBrightnessOn,
            ExecError.BrightnessOutOfRange,
            ExecError.BrightnessModeUnavailable,
            ExecError.BrightnessReadInvalid,
            ExecError.VolumeOutOfRange,
            ExecError.VolumeRangeUnavailable,
            -> ExecFailure(TaskState.Stopped, StopReason.ScreenUnclear)
        }
    }

    /** 幂等的终态写入。先写停止原因（调用方已写）、再写日志、最后写状态和 lastTerminal。 */
    private suspend fun terminate(
        state: TaskState,
        reason: StopReason?,
        cause: StopReason? = null,
    ): TaskTerminal {
        val terminal = TaskTerminal(state, reason)
        val won = synchronized(stateLock) {
            if (terminalWritten.get()) {
                false
            } else {
                terminalWritten.set(true)
                true
            }
        }
        if (!won) return _lastTerminal.value ?: terminal
        writeLog(LogEvent.Terminal(taskNumber.get(), reason, cause))
        _lastTerminal.value = terminal
        // 状态放在锁里，停止路径不会再写回「停止中」。
        synchronized(stateLock) { _state.value = state }
        return terminal
    }

    /** 停止标志已经设上时写 Stopped 并返回，否则返回 null。 */
    private suspend fun terminateIfStopped(): TaskTerminal? {
        val reason = stopController.reason.value ?: return null
        return terminate(TaskState.Stopped, reason)
    }

    /** 终态之后到达的状态写入不覆盖终态。 */
    private fun publish(next: TaskState) {
        if (terminalWritten.get()) return
        _state.value = next
    }

    private fun updateProgress(budget: TaskBudget, dumpMs: Long?) {
        _progress.value = TaskProgress(
            observations = budget.observations,
            actions = budget.actions,
            lastDumpMs = dumpMs ?: _progress.value.lastDumpMs,
        )
    }

    private suspend fun writeLog(event: LogEvent) {
        try {
            log.append(event)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 日志失败不改变任务结果
        }
    }

    private fun elapsedMs(startNanos: Long): Long =
        (System.nanoTime() - startNanos) / 1_000_000

    private data class ExecFailure(val state: TaskState, val reason: StopReason)
}
