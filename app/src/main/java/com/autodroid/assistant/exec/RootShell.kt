package com.autodroid.assistant.exec

import com.topjohnwu.superuser.Shell
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * 进程里唯一的 root shell。
 * 建 shell 和执行命令都排在名为 root-shell 的后台线程上，主线程只发起调用。
 */
object RootShell : ShellRunner {

    /** 所有 shell 调用共用这一条线程。它是守护线程，随进程退出。 */
    private val dispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "root-shell").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    init {
        // 要在第一次 getShell() 之前设好。15 秒只限制新建 shell 时的验证等待。
        Shell.setDefaultBuilder(
            Shell.Builder.create()
                .setFlags(Shell.FLAG_MOUNT_MASTER)
                .setTimeout(15)
        )
    }

    /** 建成 uid=0 的 shell 返回 true。建不起来或落到普通 sh 返回 false。 */
    override suspend fun ensureRootShell(): Boolean = withContext(dispatcher) {
        try {
            Shell.getShell().isRoot()
        } catch (e: CancellationException) {
            // 协程取消继续向外抛，不能记成没有 root。
            throw e
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 关掉当前缓存的 shell。没有建过 shell 时什么都不做。
     * 这一调用由停止路径放在专用线程上，不排在 root 调度器后面；下次 exec 会重建 shell。
     */
    override fun close() {
        try {
            // 不用 getShell()：它会现建一个 shell，未授权时可能等几十秒。
            Shell.getCachedShell()?.close()
        } catch (e: Exception) {
            // 关不掉时下一条命令会自己失败或重建；停止标志已经生效，这里不改变结果。
        }
    }

    /**
     * 串行执行一条命令，最多等 [timeoutSec] 秒。
     * 没执行成时退出码为 -1，输出为空。超时和 shell 中途退出用两个标志区分。
     */
    override suspend fun exec(command: String, timeoutSec: Int): ShellResult =
        withContext(dispatcher) {
            try {
                val shell = Shell.getShell()
                // 没有 root 就不提交命令。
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
                    // 直接关掉 shell，下次调用会重建。不能等当前命令自己结束。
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

                // shell 已经退出，或这条命令没被执行，按取消返回。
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
                // 协程取消继续向外抛，不能记成命令失败。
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
