package com.autodroid.assistant.exec

interface ShellRunner {
    suspend fun ensureRootShell(): Boolean
    suspend fun exec(command: String, timeoutSec: Int = 15): ShellResult
}
