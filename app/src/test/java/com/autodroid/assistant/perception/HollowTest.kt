package com.autodroid.assistant.perception

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HollowTest {

    @Test
    fun emptyListIsHollow() {
        assertTrue(Observation(1, emptyList()).isHollow())
    }

    @Test
    fun noTextNoDescriptionNoClickableIsHollow() {
        val observation = Observation(
            1,
            listOf(
                node(id = 1),
                node(id = 2, text = ""),
                node(id = 3, contentDescription = ""),
            ),
        )

        assertTrue(observation.isHollow())
    }

    @Test
    fun clickableIconIsNotHollow() {
        val observation = Observation(1, listOf(node(id = 1, clickable = true)))

        assertFalse(observation.isHollow())
    }

    @Test
    fun textOnlyIsNotHollow() {
        val observation = Observation(1, listOf(node(id = 1), node(id = 2, text = "时钟")))

        assertFalse(observation.isHollow())
    }

    @Test
    fun contentDescriptionOnlyIsNotHollow() {
        val observation = Observation(1, listOf(node(id = 1, contentDescription = "返回")))

        assertFalse(observation.isHollow())
    }

    @Test
    fun whitespaceCountsAsText() {
        val observation = Observation(1, listOf(node(id = 1, text = " ")))

        assertFalse(observation.isHollow())
    }

    @Test
    fun screenOffShapeIsHollow() {
        // 息屏 dump 的量级：一串没有文字、没有描述、不可点击的节点。
        val observation = Observation(1, (1..14).map { node(id = it) })

        assertTrue(observation.isHollow())
    }

    private fun node(
        id: Int,
        text: String? = null,
        contentDescription: String? = null,
        clickable: Boolean = false,
    ) = ScreenNode(
        id = id,
        text = text,
        resourceId = null,
        bounds = Bounds.EMPTY,
        clickable = clickable,
        checkable = false,
        checked = false,
        editable = false,
        focused = false,
        selected = false,
        enabled = true,
        password = false,
        packageName = null,
        contentDescription = contentDescription,
        parentId = null,
    )
}
