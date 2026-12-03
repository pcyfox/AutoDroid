package com.autodroid.assistant.task

import com.autodroid.assistant.exec.CommandExecutor
import com.autodroid.assistant.exec.ShellResult
import com.autodroid.assistant.exec.VerifiedCommands
import com.autodroid.assistant.log.LogEvent
import com.autodroid.assistant.log.LogSink
import com.autodroid.assistant.perception.ObservationStore
import com.autodroid.assistant.perception.ScreenDumper
import com.autodroid.assistant.probe.DeviceProbe
import com.autodroid.assistant.skill.VerifiedPhrases
import java.io.File
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/** JVM 引擎夹具。真实的状态机、感知、安全闸和执行器，只有 shell 和日志是假的。 */
class EngineFixture(
    build: String = VerifiedCommands.VERIFIED_BUILD,
    hasRoot: Boolean = true,
    enforcing: Boolean = true,
    budget: () -> TaskBudget = { TaskBudget() },
    foregroundPackage: String? = null,
) : AutoCloseable {

    val filesDir: File = Files.createTempDirectory("task-engine-test").toFile()
    private val cacheDir: File = File(filesDir, "cache").apply { mkdirs() }

    val shell = FakeTaskShell(hasRoot = hasRoot, enforcing = enforcing)
    val probe = DeviceProbe(shell)
    val log = RecordingLog()
    val store = ObservationStore()
    val stopController = StopController()
    val states: MutableList<TaskState> = Collections.synchronizedList(mutableListOf())

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val taskExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "task-test").apply { isDaemon = true }
    }
    private val stopExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "stop-test").apply { isDaemon = true }
    }

    val engine = TaskEngine(
        scope = scope,
        probe = probe,
        build = build,
        dumper = ScreenDumper(shell, cacheDir),
        store = store,
        executor = CommandExecutor(shell, build),
        phrases = VerifiedPhrases(filesDir, Dispatchers.IO),
        stopController = stopController,
        log = log,
        shell = shell,
        taskDispatcher = taskExecutor.asCoroutineDispatcher(),
        stopDispatcher = stopExecutor.asCoroutineDispatcher(),
        ioDispatcher = Dispatchers.IO,
        newBudget = budget,
    )

    val phraseFile: File get() = File(filesDir, "skills/verified_phrases.json")

    init {
        if (foregroundPackage != null) shell.foregroundPackage = foregroundPackage
        collectorScope.launch {
            engine.state.collect { state -> states += state }
        }
    }

    override fun close() {
        collectorScope.cancel()
        scope.cancel()
        taskExecutor.shutdownNow()
        stopExecutor.shutdownNow()
        filesDir.deleteRecursively()
    }
}

/** 线程安全的日志记录器。 */
class RecordingLog : LogSink {

    val events: MutableList<LogEvent> = Collections.synchronizedList(mutableListOf())

    /** 置上后终态行在写入前等待，用来观察「停止中」这一段。 */
    var terminalGate: TerminalGate? = null

    override suspend fun append(event: LogEvent) {
        if (event is LogEvent.Terminal) {
            terminalGate?.let { gate ->
                gate.started.countDown()
                gate.release.await(2, TimeUnit.SECONDS)
            }
        }
        events += event
    }

    override fun appendBlocking(event: LogEvent) {
        events += event
    }

    fun terminals(): List<LogEvent.Terminal> = events.filterIsInstance<LogEvent.Terminal>()

    fun tools(): List<LogEvent.Tool> = events.filterIsInstance<LogEvent.Tool>()
}

/** 卡住终态行写入的两个闸门。 */
class TerminalGate {
    val started = CountDownLatch(1)
    val release = CountDownLatch(1)
}

/** 成功、超时、非零退出三种设置命令结果，供动作错误映射的用例复用。 */
internal fun startOk() = ShellResult(0, "Status: ok", "", timedOut = false, cancelled = false)

internal fun commandTimeout() = ShellResult(-1, "", "", timedOut = true, cancelled = false)

internal fun commandFailed() = ShellResult(1, "", "", timedOut = false, cancelled = false)
