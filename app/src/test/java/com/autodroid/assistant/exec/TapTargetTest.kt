package com.autodroid.assistant.exec

import com.autodroid.assistant.perception.Bounds
import com.autodroid.assistant.perception.ScreenNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TapTargetTest {

    @Test
    fun clickableNodeIsItsOwnTarget() {
        val node = node(1, clickable = true, bounds = Bounds(10, 20, 30, 60))

        val result = resolveTapTarget(1) { id -> if (id == 1) node else null }

        val target = assertTarget(result)
        assertEquals(node, target.node)
        assertEquals(20, target.x)
        assertEquals(40, target.y)
    }

    @Test
    fun nearestClickableAncestorIsUsed() {
        val nodes = mapOf(
            1 to node(1, clickable = true, bounds = Bounds(0, 0, 100, 200)),
            2 to node(2, parentId = 1, bounds = Bounds(10, 10, 90, 190)),
            3 to node(3, parentId = 2, bounds = Bounds(20, 20, 80, 80)),
        )

        val target = assertTarget(resolveTapTarget(3) { nodes[it] })

        assertEquals(1, target.node.id)
        assertEquals(50, target.x)
        assertEquals(100, target.y)
    }

    @Test
    fun integerDivisionKeepsCenter() {
        val node = node(1, clickable = true, bounds = Bounds(1, 1, 4, 4))

        val target = assertTarget(resolveTapTarget(1) { id -> if (id == 1) node else null })

        assertEquals(2, target.x)
        assertEquals(2, target.y)
    }

    @Test
    fun missingNodeIsExpired() {
        assertEquals(
            TapResolution.NodeIdExpired,
            resolveTapTarget(7) { null },
        )
    }

    @Test
    fun missingParentIsNotClickable() {
        val node = node(1, parentId = 9, bounds = Bounds(0, 0, 10, 10))

        assertEquals(
            TapResolution.NotClickable,
            resolveTapTarget(1) { id -> if (id == 1) node else null },
        )
    }

    @Test
    fun rootWithoutParentIsNotClickable() {
        val node = node(1, bounds = Bounds(0, 0, 10, 10))

        assertEquals(
            TapResolution.NotClickable,
            resolveTapTarget(1) { id -> if (id == 1) node else null },
        )
    }

    @Test
    fun cycleIsNotClickable() {
        val nodes = mapOf(
            1 to node(1, parentId = 2, bounds = Bounds(0, 0, 10, 10)),
            2 to node(2, parentId = 1, bounds = Bounds(0, 0, 10, 10)),
        )

        assertEquals(TapResolution.NotClickable, resolveTapTarget(1) { nodes[it] })
    }

    @Test
    fun clickableNodeWithEmptyBoundsIsEmpty() {
        val node = node(1, clickable = true, bounds = Bounds(5, 5, 5, 20))

        assertEquals(
            TapResolution.EmptyBounds,
            resolveTapTarget(1) { id -> if (id == 1) node else null },
        )
    }

    private fun assertTarget(resolution: TapResolution): TapTarget {
        assertTrue("expected target but was $resolution", resolution is TapResolution.Target)
        return (resolution as TapResolution.Target).target
    }

    private fun node(
        id: Int,
        clickable: Boolean = false,
        bounds: Bounds = Bounds(0, 0, 10, 10),
        parentId: Int? = null,
    ) = ScreenNode(
        id = id,
        text = null,
        resourceId = null,
        bounds = bounds,
        clickable = clickable,
        checkable = false,
        checked = false,
        editable = false,
        focused = false,
        selected = false,
        enabled = true,
        password = false,
        packageName = "com.android.settings",
        contentDescription = null,
        parentId = parentId,
    )
}
