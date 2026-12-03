package com.autodroid.assistant.perception

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ObservationStoreTest {

    @Test
    fun emptyStoreReturnsNull() {
        val store = ObservationStore()

        assertNull(store.currentObservationId())
        assertNull(store.node(1))
    }

    @Test
    fun replaceMakesNodesReachable() {
        val store = ObservationStore()
        store.replace(observation(7, 1, 2))

        assertEquals(7L, store.currentObservationId())
        assertEquals("n1@7", store.node(1)?.text)
        assertEquals("n2@7", store.node(2)?.text)
    }

    @Test
    fun oldIdsAreGoneAfterReplace() {
        val store = ObservationStore()
        store.replace(observation(1, 1, 2))
        store.replace(observation(2, 1))

        assertEquals(2L, store.currentObservationId())
        assertEquals("n1@2", store.node(1)?.text)
        assertNull(store.node(2))
    }

    @Test
    fun replacingTwiceKeepsOnlyLastObservation() {
        val store = ObservationStore()
        store.replace(observation(1, 1, 2))
        store.replace(observation(2, 1, 2))
        store.replace(observation(3, 1, 2))

        assertEquals(3L, store.currentObservationId())
        assertEquals("n1@3", store.node(1)?.text)
        assertEquals("n2@3", store.node(2)?.text)
    }

    @Test
    fun sameIdReturnsNewNode() {
        val store = ObservationStore()
        val old = node(1, "old")
        val new = node(1, "new")
        store.replace(Observation(1, listOf(old)))
        store.replace(Observation(2, listOf(new)))

        assertEquals(new, store.node(1))
    }

    @Test
    fun zeroAndNegativeIdsReturnNull() {
        val store = ObservationStore()
        store.replace(observation(1, 1, 2))

        assertNull(store.node(0))
        assertNull(store.node(-1))
        assertNull(store.node(3))
    }

    private fun observation(id: Long, vararg ids: Int) =
        Observation(id, ids.map { node(it, "n$it@$id") })

    private fun node(id: Int, text: String?) = ScreenNode(
        id = id,
        text = text,
        resourceId = null,
        bounds = Bounds.EMPTY,
        clickable = false,
        checkable = false,
        checked = false,
        editable = false,
        focused = false,
        selected = false,
        enabled = true,
        password = false,
        packageName = null,
        contentDescription = null,
        parentId = null,
    )
}
