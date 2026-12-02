package com.autodroid.assistant.task

import com.autodroid.assistant.log.LogEvent
import com.autodroid.assistant.log.LogSink
import java.io.IOException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StopControllerTest {

    @Test
    fun firstRequestLogsOneTerminal() = runBlocking {
        val log = RecordingLog()
        val scope = newScope()
        val controller = StopController(log, scope)

        assertTrue(controller.request(StopReason.UserStop))
        joinChildren(scope)

        assertEquals(StopReason.UserStop, controller.reason.value)
        assertEquals(listOf(LogEvent.Terminal(task = 0, reason = StopReason.UserStop)), log.events)
        scope.cancel()
    }

    @Test
    fun secondRequestDoesNotLogAgain() = runBlocking {
        val log = RecordingLog()
        val scope = newScope()
        val controller = StopController(log, scope)

        assertTrue(controller.request(StopReason.UserStop))
        assertFalse(controller.request(StopReason.UserStop))
        joinChildren(scope)

        assertEquals(1, log.events.size)
        assertEquals(StopReason.UserStop, controller.reason.value)
        scope.cancel()
    }

    @Test
    fun clearAllowsAnotherRequest() = runBlocking {
        val log = RecordingLog()
        val scope = newScope()
        val controller = StopController(log, scope)
        controller.request(StopReason.UserStop)
        joinChildren(scope)

        controller.clear()

        assertNull(controller.reason.value)
        assertTrue(controller.request(StopReason.UserStop))
        joinChildren(scope)
        assertEquals(2, log.events.size)
        scope.cancel()
    }

    @Test
    fun appendFailureDoesNotEscape() = runBlocking {
        var uncaught: Throwable? = null
        val handler = CoroutineExceptionHandler { _, throwable -> uncaught = throwable }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + handler)
        val log = RecordingLog()
        log.failure = IOException("disk full")
        val controller = StopController(log, scope)

        assertTrue(controller.request(StopReason.UserStop))
        joinChildren(scope)

        assertNull(uncaught)
        assertEquals(StopReason.UserStop, controller.reason.value)
        assertTrue(log.events.isEmpty())
        scope.cancel()
    }

    private fun newScope(): CoroutineScope {
        return CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    }

    private suspend fun joinChildren(scope: CoroutineScope) {
        scope.coroutineContext[Job]?.children?.toList()?.forEach { child -> child.join() }
    }

    private class RecordingLog : LogSink {
        val events = mutableListOf<LogEvent>()
        var failure: Throwable? = null

        override suspend fun append(event: LogEvent) {
            failure?.let { throw it }
            events += event
        }

        override fun appendBlocking(event: LogEvent) {
            failure?.let { throw it }
            events += event
        }
    }
}
