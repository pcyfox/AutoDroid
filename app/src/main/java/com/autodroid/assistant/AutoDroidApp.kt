package com.autodroid.assistant

import android.app.Application
import com.autodroid.assistant.data.AndroidKeystoreAliasEraser
import com.autodroid.assistant.data.LocalData
import com.autodroid.assistant.data.LocalDataEraser
import com.autodroid.assistant.exec.RootShell
import com.autodroid.assistant.log.OperationLog
import com.autodroid.assistant.log.UncaughtExceptionLogger
import com.autodroid.assistant.perception.DumpFile
import com.autodroid.assistant.probe.DeviceProbe
import com.autodroid.assistant.task.StopController
import java.io.File
import java.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 进程入口。设备探针、操作日志、停止标志和本机数据删除都挂在这里，界面重建不会新建它们。 */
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

    override fun onCreate() {
        super.onCreate()
        operationLog = OperationLog(
            file = File(filesDir, "${LocalData.LOGS_DIR}/${LocalData.OPS_LOG_FILE}"),
            clock = Clock.systemDefaultZone(),
            ioDispatcher = Dispatchers.IO,
        )
        stopController = StopController(operationLog, appScope)
        localDataEraser = LocalDataEraser(
            filesDir = filesDir,
            operationLog = operationLog,
            keystore = AndroidKeystoreAliasEraser(),
            alias = LocalData.KEYSTORE_ALIAS,
        )
        // 上次进程可能在 dump 中途被杀，finally 没机会执行。只删这一个固定文件。
        DumpFile.delete(cacheDir)
        // 先接上崩溃日志，再整理旧日志、检查设备。后两件事互不等待。
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(UncaughtExceptionLogger(operationLog, previous))
        appScope.launch { operationLog.prune() }
        appScope.launch { deviceProbe.check() }
    }
}
