package com.autodroid.assistant.perception

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class StructureFingerprintTest {

    @Test
    fun textChangeKeepsFingerprint() {
        val first = observation(node(text = "09:30"))
        val second = observation(node(text = "09:31"))

        assertEquals(first.structureFingerprint(), second.structureFingerprint())
    }

    @Test
    fun checkedChangeChangesFingerprint() {
        assertNotEquals(
            observation(node(checked = false)).structureFingerprint(),
            observation(node(checked = true)).structureFingerprint(),
        )
    }

    @Test
    fun packageChangeChangesFingerprint() {
        assertNotEquals(
            observation(node(packageName = "com.android.settings")).structureFingerprint(),
            observation(node(packageName = "com.google.android.deskclock")).structureFingerprint(),
        )
    }

    @Test
    fun boundsChangeChangesFingerprint() {
        assertNotEquals(
            observation(node(bounds = Bounds(0, 0, 10, 10))).structureFingerprint(),
            observation(node(bounds = Bounds(0, 0, 10, 20))).structureFingerprint(),
        )
    }

    @Test
    fun clickableChangeChangesFingerprint() {
        assertNotEquals(
            observation(node(clickable = false)).structureFingerprint(),
            observation(node(clickable = true)).structureFingerprint(),
        )
    }

    @Test
    fun selectedChangeChangesFingerprint() {
        assertNotEquals(
            observation(node(selected = false)).structureFingerprint(),
            observation(node(selected = true)).structureFingerprint(),
        )
    }

    @Test
    fun enabledChangeChangesFingerprint() {
        assertNotEquals(
            observation(node(enabled = true)).structureFingerprint(),
            observation(node(enabled = false)).structureFingerprint(),
        )
    }

    @Test
    fun contentDescriptionChangeKeepsFingerprint() {
        assertEquals(
            observation(node(contentDescription = "打开设置")).structureFingerprint(),
            observation(node(contentDescription = "关闭设置")).structureFingerprint(),
        )
    }

    private fun observation(vararg nodes: ScreenNode) = Observation(1, nodes.toList())

    private fun node(
        text: String? = null,
        contentDescription: String? = null,
        resourceId: String? = "com.android.settings:id/row",
        bounds: Bounds = Bounds(0, 0, 100, 100),
        clickable: Boolean = false,
        checked: Boolean = false,
        selected: Boolean = false,
        enabled: Boolean = true,
        packageName: String = "com.android.settings",
    ) = ScreenNode(
        id = 1,
        text = text,
        resourceId = resourceId,
        bounds = bounds,
        clickable = clickable,
        checkable = false,
        checked = checked,
        editable = false,
        focused = false,
        selected = selected,
        enabled = enabled,
        password = false,
        packageName = packageName,
        contentDescription = contentDescription,
        parentId = null,
    )
}
