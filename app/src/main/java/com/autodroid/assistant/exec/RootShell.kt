package com.autodroid.assistant.exec

import com.topjohnwu.superuser.Shell
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

object RootShell : ShellRunner {

    private val dispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "root-shell").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    init {
        Shell.setDefaultBuilder(
            Shell.Builder.create()
                .setFlags(Shell.FLAG_MOUNT_MASTER)
                .setTimeout(15)
        )
    }

    override suspend fun ensureRootShell(): Boolean = withContext(dispatcher) {
        try {
            Shell.getShell().isRoot()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    override suspend fun exec(command: String, timeoutSec: Int): ShellResult =
        withContext(dispatcher) {
            try {
                val shell = Shell.getShell()
                if (!shell.isRoot()) {
                    return@withContext ShellResult(
                        exitCode = -1,
                        stdout = "",
                        stderr = "",
                        timedOut = false,
                        cancelled = false,
                    )
                }

                val stdout = mutableListOf<String>()
                val stderr = mutableListOf<String>()
                val future = shell.newJob().add(command).to(stdout, stderr).enqueue()
                val result = try {
                    future.get(timeoutSec.toLong(), TimeUnit.SECONDS)
                } catch (e: TimeoutException) {
                    shell.close()
                    return@withContext ShellResult(
                        exitCode = -1,
                        stdout = "",
                        stderr = "",
                        timedOut = true,
                        cancelled = false,
                    )
                } catch (e: InterruptedException) {
                    return@withContext ShellResult(
                        exitCode = -1,
                        stdout = "",
                        stderr = "",
                        timedOut = false,
                        cancelled = true,
                    )
                }

                if (!shell.isAlive() || result.code == Shell.Result.JOB_NOT_EXECUTED) {
                    ShellResult(
                        exitCode = -1,
                        stdout = "",
                        stderr = "",
                        timedOut = false,
                        cancelled = true,
                    )
                } else {
                    ShellResult(
                        exitCode = result.code,
                        stdout = stdout.joinToString("\n"),
                        stderr = stderr.joinToString("\n"),
                        timedOut = false,
                        cancelled = false,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ShellResult(
                    exitCode = -1,
                    stdout = "",
                    stderr = "",
                    timedOut = false,
                    cancelled = false,
                )
            }
        }
}
