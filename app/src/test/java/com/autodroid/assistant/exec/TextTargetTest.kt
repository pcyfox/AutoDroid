package com.autodroid.assistant.exec

import com.autodroid.assistant.perception.Bounds
import com.autodroid.assistant.perception.ScreenNode
import org.junit.Assert.assertEquals
import org.junit.Test

class TextTargetTest {

    @Test
    fun fullMatchIsFound() {
        val candidates = listOf(
            candidate(resourceId = "com.android.settings:id/other", text = "别的"),
            candidate(resourceId = RESOURCE_ID, text = TEXT),
        )

        assertEquals(TextTargetResolution.Found(1), resolveTextTarget(observed(text = TEXT), candidates))
    }

    @Test
    fun differentResourceIdIsNotFound() {
        val candidates = listOf(candidate(resourceId = "com.android.settings:id/other", text = TEXT))

        assertEquals(TextTargetResolution.NotFound, resolveTextTarget(observed(text = TEXT), candidates))
    }

    @Test
    fun observedWithoutIdMatchesByBoundsAndText() {
        val candidates = listOf(candidate(resourceId = RESOURCE_ID, text = TEXT))

        assertEquals(
            TextTargetResolution.Found(0),
            resolveTextTarget(observed(resourceId = null, text = TEXT), candidates),
        )
    }

    @Test
    fun emptyResourceIdIsTreatedAsAbsent() {
        val candidates = listOf(candidate(resourceId = RESOURCE_ID, text = TEXT))

        assertEquals(
            TextTargetResolution.Found(0),
            resolveTextTarget(observed(resourceId = "", text = TEXT), candidates),
        )
    }

    @Test
    fun boundsDifferByOnePixelIsNotFound() {
        val edges = listOf(
            Bounds(11, 20, 300, 80),
            Bounds(10, 21, 300, 80),
            Bounds(10, 20, 301, 80),
            Bounds(10, 20, 300, 81),
        )
        edges.forEach { shifted ->
            val candidates = listOf(candidate(resourceId = RESOURCE_ID, bounds = shifted, text = TEXT))

            assertEquals(
                "shifted bounds $shifted",
                TextTargetResolution.NotFound,
                resolveTextTarget(observed(text = TEXT), candidates),
            )
        }
    }

    @Test
    fun textMustMatchExactly() {
        listOf("Settings", "设置 ", "設置").forEach { other ->
            val candidates = listOf(candidate(resourceId = RESOURCE_ID, text = other))

            assertEquals(
                "candidate text $other",
                TextTargetResolution.NotFound,
                resolveTextTarget(observed(text = "设置"), candidates),
            )
        }
        val exact = listOf(candidate(resourceId = RESOURCE_ID, text = "设置"))

        assertEquals(
            TextTargetResolution.Found(0),
            resolveTextTarget(observed(text = "设置"), exact),
        )
    }

    @Test
    fun nullAndEmptyTextAreTheSame() {
        val empty = listOf(candidate(resourceId = RESOURCE_ID, text = ""))
        val emptyText = listOf(candidate(resourceId = RESOURCE_ID, text = null))

        assertEquals(
            TextTargetResolution.Found(0),
            resolveTextTarget(observed(text = null), empty),
        )
        assertEquals(
            TextTargetResolution.Found(0),
            resolveTextTarget(observed(text = null), emptyText),
        )
    }

    @Test
    fun duplicateIdMatchesOnlyTheSameBounds() {
        val candidates = listOf(
            candidate(resourceId = RESOURCE_ID, bounds = Bounds(10, 200, 300, 260), text = TEXT),
            candidate(resourceId = RESOURCE_ID, bounds = BOUNDS, text = TEXT),
        )

        assertEquals(TextTargetResolution.Found(1), resolveTextTarget(observed(text = TEXT), candidates))
    }

    @Test
    fun exactDuplicateIsAmbiguous() {
        val candidates = listOf(
            candidate(resourceId = RESOURCE_ID, text = TEXT),
            candidate(resourceId = RESOURCE_ID, text = TEXT),
        )

        assertEquals(TextTargetResolution.Ambiguous, resolveTextTarget(observed(text = TEXT), candidates))
    }

    @Test
    fun nonEditableCandidateIsNotFound() {
        val candidates =
            listOf(candidate(resourceId = RESOURCE_ID, text = TEXT, editable = false))

        assertEquals(TextTargetResolution.NotFound, resolveTextTarget(observed(text = TEXT), candidates))
    }

    private fun observed(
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

    private class Candidate(
        override val resourceId: String?,
        override val bounds: Bounds,
        override val text: String?,
        override val editable: Boolean,
    ) : TextInputNode {
        override val children: List<TextInputNode> get() = emptyList()

        override fun setText(text: String): Boolean = true

        override fun refresh(): Boolean = true
    }

    private fun candidate(
        resourceId: String?,
        bounds: Bounds = BOUNDS,
        text: String? = null,
        editable: Boolean = true,
    ) = Candidate(resourceId, bounds, text, editable)

    private companion object {
        const val PACKAGE = "com.android.settings"
        const val RESOURCE_ID = "com.android.settings:id/search_src_text"
        const val TEXT = "设置"
        val BOUNDS = Bounds(10, 20, 300, 80)
    }
}
