package com.autodroid.assistant

import android.app.Application
import com.autodroid.assistant.exec.RootShell
import com.autodroid.assistant.probe.DeviceProbe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AutoDroidApp : Application() {

    val deviceProbe = DeviceProbe(RootShell)
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        appScope.launch { deviceProbe.check() }
    }
}
