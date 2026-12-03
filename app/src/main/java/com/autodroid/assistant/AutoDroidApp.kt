package com.autodroid.assistant

import android.app.Application
import android.os.Build
import com.autodroid.assistant.data.AndroidKeystoreAliasEraser
import com.autodroid.assistant.data.AndroidKeystoreKeyProtector
import com.autodroid.assistant.data.ApiKeyStore
import com.autodroid.assistant.data.LocalData
import com.autodroid.assistant.data.LocalDataEraser
import com.autodroid.assistant.exec.CommandExecutor
import com.autodroid.assistant.exec.RootShell
import com.autodroid.assistant.exec.ServiceAccessibilityTextInput
import com.autodroid.assistant.log.OperationLog
import com.autodroid.assistant.log.UncaughtExceptionLogger
import com.autodroid.assistant.perception.DumpFile
import com.autodroid.assistant.perception.ObservationStore
import com.autodroid.assistant.perception.ScreenDumper
import com.autodroid.assistant.probe.A11yConfirmationRunner
import com.autodroid.assistant.probe.A11yConfirmationStore
import com.autodroid.assistant.probe.AndroidConfirmationChecks
import com.autodroid.assistant.probe.DeviceProbe
import com.autodroid.assistant.skill.VerifiedPhrases
import com.autodroid.assistant.task.StopController
import com.autodroid.assistant.task.TaskEngine
import java.io.File
import java.time.Clock
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch

/**
 * 进程入口。设备探针、操作日志、停止标志、任务引擎和本机数据删除都挂在这里，界面重建不会新建它们。
 */
class AutoDroidApp : Application() {

    /** 进程内唯一的设备探针。界面只订阅结果，不自己再查一次。 */
    val deviceProbe = DeviceProbe(RootShell)

    /** 进程级协程。界面关掉后，启动时的日志整理和设备检查仍会跑完。 */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** 本机操作日志。filesDir 要等应用创建后才有，所以在 onCreate 里赋值。 */
    lateinit var operationLog: OperationLog
        private set

    /** 进程内停止标志。进程被杀掉后清空，日志文件还在。 */
    lateinit var stopController: StopController
        private set

    /** 删除 Keystore 别名、密钥目录、说法目录和日志目录。 */
    lateinit var localDataEraser: LocalDataEraser
        private set

    /** API 密钥文件和 Keystore 别名的唯一入口。界面只读状态，不自己加解密。 */
    lateinit var apiKeyStore: ApiKeyStore
        private set

    /** 唯一的任务引擎。Activity 只调用它、订阅它，不持有任务。 */
    lateinit var taskEngine: TaskEngine
        private set

    /** 无障碍确认结果文件的唯一入口。 */
    lateinit var a11yConfirmationStore: A11yConfirmationStore
        private set

    /** 无障碍三项确认。只在用户按下确认页的按钮时运行。 */
    lateinit var a11yConfirmationRunner: A11yConfirmationRunner
        private set

    override fun onCreate() {
        super.onCreate()
        operationLog = OperationLog(
            file = File(filesDir, "${LocalData.LOGS_DIR}/${LocalData.OPS_LOG_FILE}"),
            clock = Clock.systemDefaultZone(),
            ioDispatcher = Dispatchers.IO,
        )
        stopController = StopController()
        localDataEraser = LocalDataEraser(
            filesDir = filesDir,
            operationLog = operationLog,
            keystore = AndroidKeystoreAliasEraser(),
            alias = LocalData.KEYSTORE_ALIAS,
        )
        apiKeyStore = ApiKeyStore(
            filesDir = filesDir,
            protector = AndroidKeystoreKeyProtector(LocalData.KEYSTORE_ALIAS),
            ioDispatcher = Dispatchers.IO,
        )
        // 状态机在单线程 task 上跑，关 shell 在单线程 stop 上，都不占主线程和 root 线程。
        val taskDispatcher = singleThread("task")
        val stopDispatcher = singleThread("stop")
        taskEngine = TaskEngine(
            scope = appScope,
            probe = deviceProbe,
            build = Build.DISPLAY,
            dumper = ScreenDumper(RootShell, cacheDir),
            store = ObservationStore(),
            executor = CommandExecutor(RootShell, Build.DISPLAY),
            phrases = VerifiedPhrases(filesDir, Dispatchers.IO),
            stopController = stopController,
            log = operationLog,
            shell = RootShell,
            taskDispatcher = taskDispatcher,
            stopDispatcher = stopDispatcher,
            ioDispatcher = Dispatchers.IO,
        )
        // 上次进程可能在 dump 中途被杀，finally 没机会执行。只删这一个固定文件。
        DumpFile.delete(cacheDir)
        a11yConfirmationStore = A11yConfirmationStore(
            file = File(filesDir, "${LocalData.A11Y_DIR}/${LocalData.CONFIRMATION_FILE}"),
            build = Build.DISPLAY,
            clock = Clock.systemDefaultZone(),
            ioDispatcher = Dispatchers.IO,
        )
        a11yConfirmationRunner = A11yConfirmationRunner(
            checks = AndroidConfirmationChecks(this, ServiceAccessibilityTextInput()),
            store = a11yConfirmationStore,
            scope = appScope,
        )
        // 先接上崩溃日志，再整理旧日志、检查设备。后两件事互不等待。
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(
            UncaughtExceptionLogger(operationLog, previous) { taskEngine.currentTaskNumber },
        )
        appScope.launch { operationLog.prune() }
        appScope.launch { deviceProbe.check() }
        appScope.launch { a11yConfirmationStore.refresh() }
        appScope.launch { apiKeyStore.refresh() }
    }

    /** 守护单线程调度器，写法同 root-shell。随进程退出。 */
    private fun singleThread(name: String): CoroutineDispatcher =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, name).apply { isDaemon = true }
        }.asCoroutineDispatcher()
}
