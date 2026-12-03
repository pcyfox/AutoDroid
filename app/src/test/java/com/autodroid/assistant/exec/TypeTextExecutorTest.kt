package com.autodroid.assistant.exec

import android.os.RemoteException
import com.autodroid.assistant.perception.Bounds
import com.autodroid.assistant.perception.Observation
import com.autodroid.assistant.perception.ObservationStore
import com.autodroid.assistant.perception.ScreenNode
import java.util.concurrent.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TypeTextExecutorTest {

    @Test
    fun unknownNodeIdIsExpiredBeforeReadingTheTree() = runBlocking {
        val session = FakeSession(rootNode = FakeNode())
        val store = storeWith(observationId = 5, observed = observedNode())

        assertEquals(
            ExecResult.Failure(ExecError.NodeIdExpired),
            executor(session).typeText(store, nodeId = 2, text = TEXT, expectedObservationId = 5),
        )
        assertEquals(0, session.connectedCalls)
        assertEquals(0, session.rootCalls)
    }

    @Test
    fun staleObservationIdIsExpiredBeforeLookup() = runBlocking {
        // 新观察里恰好也有同号节点，旧代次仍必须拒绝。
        val session = FakeSession(rootNode = FakeNode())
        val store = storeWith(observationId = 2, observed = observedNode())

        assertEquals(
            ExecResult.Failure(ExecError.NodeIdExpired),
            executor(session).typeText(store, nodeId = 1, text = TEXT, expectedObservationId = 1),
        )
        assertEquals(0, session.rootCalls)
    }

    @Test
    fun nonEditableNodeIsRejectedBeforeReadingTheTree() = runBlocking {
        val session = FakeSession(rootNode = FakeNode())
        val store = storeWith(observationId = 1, observed = observedNode(editable = false))

        assertEquals(
            ExecResult.Failure(ExecError.TargetNotEditable),
            executor(session).typeText(store, nodeId = 1, text = TEXT, expectedObservationId = 1),
        )
        assertEquals(0, session.rootCalls)
    }

    @Test
    fun zeroWidthOrHeightBoundsIsEmptyBounds() = runBlocking {
        listOf(Bounds(10, 10, 10, 100), Bounds(10, 10, 100, 10)).forEach { bounds ->
            val session = FakeSession(rootNode = FakeNode(bounds = bounds))
            val store = storeWith(observationId = 1, observed = observedNode(bounds = bounds))

            assertEquals(
                "bounds $bounds",
                ExecResult.Failure(ExecError.EmptyBounds),
                executor(session).typeText(store, nodeId = 1, text = TEXT, expectedObservationId = 1),
            )
            assertEquals(0, session.rootCalls)
        }
    }

    @Test
    fun disconnectedServiceIsInputChannelUnavailable() = runBlocking {
        val session = FakeSession(connected = false, rootNode = FakeNode())
        val store = storeWith(observationId = 1, observed = observedNode())

        assertEquals(
            ExecResult.Failure(ExecError.InputChannelUnavailable),
            executor(session).typeText(store, nodeId = 1, text = TEXT, expectedObservationId = 1),
        )
        assertEquals(1, session.connectedCalls)
        assertEquals(0, session.rootCalls)
    }

    @Test
    fun missingActiveWindowIsInputChannelUnavailable() = runBlocking {
        val session = FakeSession(rootNode = null)
        val store = storeWith(observationId = 1, observed = observedNode())

        assertEquals(
            ExecResult.Failure(ExecError.InputChannelUnavailable),
            executor(session).typeText(store, nodeId = 1, text = TEXT, expectedObservationId = 1),
        )
        assertEquals(1, session.rootCalls)
    }

    @Test
    fun unmatchedTargetIsInputChannelUnavailable() = runBlocking {
        val session = FakeSession(rootNode = FakeNode(initialText = "别的"))
        val store = storeWith(observationId = 1, observed = observedNode(text = TEXT))

        assertEquals(
            ExecResult.Failure(ExecError.InputChannelUnavailable),
            executor(session).typeText(store, nodeId = 1, text = TEXT, expectedObservationId = 1),
        )
    }

    @Test
    fun multipleMatchesAreInputChannelUnavailable() = runBlocking {
        val session = FakeSession(rootNode = FakeNode(childrenNodes = listOf(FakeNode(), FakeNode())))
        val store = storeWith(observationId = 1, observed = observedNode())

        assertEquals(
            ExecResult.Failure(ExecError.InputChannelUnavailable),
            executor(session).typeText(store, nodeId = 1, text = TEXT, expectedObservationId = 1),
        )
    }

    @Test
    fun rejectedActionIsInputChannelUnavailable() = runBlocking {
        val target = FakeNode(acceptWrite = false)
        val session = FakeSession(rootNode = target)
        val store = storeWith(observationId = 1, observed = observedNode())

        assertEquals(
            ExecResult.Failure(ExecError.InputChannelUnavailable),
            executor(session).typeText(store, nodeId = 1, text = TEXT, expectedObservationId = 1),
        )
        assertEquals(0, target.refreshCalls)
    }

    @Test
    fun refreshFailureIsInputChannelUnavailable() = runBlocking {
        val target = FakeNode(refreshSucceeds = false)
        val session = FakeSession(rootNode = target)
        val store = storeWith(observationId = 1, observed = observedNode())

        assertEquals(
            ExecResult.Failure(ExecError.InputChannelUnavailable),
            executor(session).typeText(store, nodeId = 1, text = TEXT, expectedObservationId = 1),
        )
        assertEquals(1, target.refreshCalls)
    }

    @Test
    fun readBackMismatchIsTextWriteMismatch() = runBlocking {
        val target = FakeNode(stored = { "被过滤器改过" })
        val session = FakeSession(rootNode = target)
        val store = storeWith(observationId = 1, observed = observedNode())

        assertEquals(
            ExecResult.Failure(ExecError.TextWriteMismatch),
            executor(session).typeText(store, nodeId = 1, text = TEXT, expectedObservationId = 1),
        )
    }

    @Test
    fun successReadsBackTheRefreshedText() = runBlocking {
        val target = FakeNode()
        val session = FakeSession(rootNode = target)
        val store = storeWith(observationId = 1, observed = observedNode())

        assertEquals(
            ExecResult.Success(Unit),
            executor(session).typeText(store, nodeId = 1, text = TEXT, expectedObservationId = 1),
        )
        assertEquals(TEXT, target.lastRequested)
        assertEquals(1, target.setTextCalls)
        assertEquals(1, target.refreshCalls)
        // 只有 refresh() 之后 text 才读到新值，步骤 3 读的必须是刷新后的文本。
        assertEquals(TEXT, target.text)
    }

    @Test
    fun emptyStringClearsTheField() = runBlocking {
        val target = FakeNode(initialText = "旧文本")
        val session = FakeSession(rootNode = target)
        val store = storeWith(observationId = 1, observed = observedNode(text = "旧文本"))

        assertEquals(
            ExecResult.Success(Unit),
            executor(session).typeText(store, nodeId = 1, text = "", expectedObservationId = 1),
        )
        assertEquals("", target.lastRequested)
        assertEquals("", target.text)
    }

    @Test
    fun accessibilityExceptionsAreInputChannelUnavailable() {
        listOf(
            RemoteException("service died"),
            IllegalStateException("node detached"),
            SecurityException("window not accessible"),
        ).forEach { error ->
            val store = storeWith(observationId = 1, observed = observedNode())

            assertEquals(
                "exception ${error::class.simpleName}",
                ExecResult.Failure(ExecError.InputChannelUnavailable),
                runBlocking {
                    executor(ThrowingSession(error)).typeText(store, 1, TEXT, 1)
                },
            )
        }
    }

    @Test
    fun cancellationIsNotConvertedToChannelError() {
        val store = storeWith(observationId = 1, observed = observedNode())

        val thrown = assertThrows(CancellationException::class.java) {
            runBlocking {
                executor(ThrowingSession(CancellationException("cancelled")))
                    .typeText(store, 1, TEXT, 1)
            }
        }
        assertTrue(thrown is CancellationException)
    }

    private fun executor(session: TextInputSession) = TypeTextExecutor(session, Dispatchers.Unconfined)

    private fun storeWith(observationId: Long, observed: ScreenNode) =
        ObservationStore().apply { replace(Observation(observationId, listOf(observed))) }

    private fun observedNode(
        resourceId: String? = RESOURCE_ID,
        bounds: Bounds = BOUNDS,
        text: String? = null,
        editable: Boolean = true,
    ) = ScreenNode(
        id = 1,
        text = text,
        resourceId = resourceId,
        bounds = bounds,
        clickable = false,
        checkable = false,
        checked = false,
        editable = editable,
        focused = false,
        selected = false,
        enabled = true,
        password = false,
        packageName = PACKAGE,
        contentDescription = null,
        parentId = null,
    )

    private class FakeSession(
        private val connected: Boolean = true,
        private val rootNode: TextInputNode? = null,
    ) : TextInputSession {
        var connectedCalls = 0
            private set
        var rootCalls = 0
            private set

        override fun isConnected(): Boolean {
            connectedCalls++
            return connected
        }

        override fun root(): TextInputNode? {
            rootCalls++
            return rootNode
        }
    }

    private class ThrowingSession(private val error: Exception) : TextInputSession {
        override fun isConnected(): Boolean = true

        override fun root(): TextInputNode? = throw error
    }

    /** setText 只改待提交值，refresh 之后 [text] 才返回新值，模拟真实节点。 */
    private class FakeNode(
        override val resourceId: String? = RESOURCE_ID,
        override val bounds: Bounds = BOUNDS,
        initialText: String? = null,
        override val editable: Boolean = true,
        private val childrenNodes: List<TextInputNode> = emptyList(),
        private val acceptWrite: Boolean = true,
        private val refreshSucceeds: Boolean = true,
        private val stored: (String) -> String? = { it },
    ) : TextInputNode {
        private var committed: String? = initialText
        private var pending: String? = initialText

        var lastRequested: String? = null
            private set
        var setTextCalls = 0
            private set
        var refreshCalls = 0
            private set

        override val text: String? get() = committed

        override val children: List<TextInputNode> get() = childrenNodes

        override fun setText(text: String): Boolean {
            setTextCalls++
            lastRequested = text
            if (!acceptWrite) return false
            pending = stored(text)
            return true
        }

        override fun refresh(): Boolean {
            refreshCalls++
            if (!refreshSucceeds) return false
            committed = pending
            return true
        }
    }

    private companion object {
        const val PACKAGE = "com.autodroid.assistant"
        const val RESOURCE_ID = "com.autodroid.assistant:id/a11y_test_input"
        const val TEXT = "中文输入确认"
        val BOUNDS = Bounds(10, 20, 300, 80)
    }
}
