package com.autodroid.assistant.exec

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LaunchAppDeviceTest {

    @Test
    fun everyVerifiedPackageLaunchesAndBecomesForeground(): Unit = runBlocking {
        assertTrue("root shell unavailable", RootShell.ensureRootShell())
        val executor = ExecDeviceSupport.executor()

        VerifiedApps.packages.forEach { packageName ->
            assertEquals(packageName, ExecResult.Success(Unit), executor.launchApp(packageName))
            Thread.sleep(900)
            assertEquals(packageName, ExecDeviceSupport.foregroundPackage())
        }
    }

    @Test
    fun unlistedAndMissingPackagesAreRejected(): Unit = runBlocking {
        assertTrue("root shell unavailable", RootShell.ensureRootShell())
        val executor = ExecDeviceSupport.executor()

        assertEquals(
            ExecResult.Failure(ExecError.AppNotVerified),
            executor.launchApp("com.google.android.calculator"),
        )
        assertEquals(
            ExecResult.Failure(ExecError.AppNotVerified),
            executor.launchApp("com.autodroid.nonexistent"),
        )

        executor.launchApp(ExecDeviceSupport.SELF)
        Thread.sleep(700)
        assertEquals(ExecDeviceSupport.SELF, ExecDeviceSupport.foregroundPackage())
    }
}
