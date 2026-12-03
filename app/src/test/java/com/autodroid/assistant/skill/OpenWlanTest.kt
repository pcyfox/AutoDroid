package com.autodroid.assistant.skill

import com.autodroid.assistant.perception.Bounds
import com.autodroid.assistant.perception.Observation
import com.autodroid.assistant.perception.ScreenNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenWlanTest {

    @Test
    fun startsWithSettingsAndProgressesThroughSteps() {
        val procedure = OpenWlan()

        assertFalse(procedure.isConfirming())
        assertEquals(ProcedureStep.OpenSettings, procedure.nextStep(observation()))
        assertFalse(procedure.isConfirming())

        assertEquals(ProcedureStep.TapNode(1), procedure.nextStep(settingsHome()))
        assertFalse(procedure.isConfirming())

        assertEquals(ProcedureStep.TapNode(1), procedure.nextStep(networkPage()))
        assertTrue(procedure.isConfirming())

        assertEquals(ProcedureStep.Complete, procedure.nextStep(internetPage(checked = true)))
    }

    @Test
    fun switchOffTapsRowAndConfirmsAfterwards() {
        val procedure = OpenWlan()
        procedure.nextStep(observation())
        procedure.nextStep(settingsHome())
        procedure.nextStep(networkPage())
        assertTrue(procedure.isConfirming())

        assertEquals(ProcedureStep.TapNode(3), procedure.nextStep(internetPage(checked = false)))
        assertTrue(procedure.isConfirming())
        assertEquals(ProcedureStep.Complete, procedure.nextStep(internetPage(checked = true)))
    }

    @Test
    fun missingTextIsUnexpectedScreen() {
        val procedure = OpenWlan()
        procedure.nextStep(observation())

        assertEquals(ProcedureStep.UnexpectedScreen, procedure.nextStep(observation()))
    }

    @Test
    fun missingInternetRowIsUnexpectedScreen() {
        val procedure = OpenWlan()
        procedure.nextStep(observation())
        procedure.nextStep(settingsHome())

        assertEquals(ProcedureStep.UnexpectedScreen, procedure.nextStep(observation()))
    }

    @Test
    fun missingTitleOrSwitchIsUnexpectedScreen() {
        val withoutTitle = observation(
            node(id = 1, resourceId = OpenWlan.SWITCH_ID, checked = true),
        )
        val withoutSwitch = observation(node(id = 1, text = OpenWlan.TITLE_TEXT))
        val procedure = atWlanPage()

        assertEquals(ProcedureStep.UnexpectedScreen, procedure.nextStep(withoutTitle))
        assertEquals(
            ProcedureStep.UnexpectedScreen,
            atWlanPage().nextStep(withoutSwitch),
        )
    }

    @Test
    fun switchWithoutClickableAncestorFallsBackToSwitchText() {
        val procedure = atWlanPage()
        val observation = observation(
            node(id = 1, text = OpenWlan.TITLE_TEXT),
            node(id = 2, resourceId = OpenWlan.SWITCH_ID, checked = false, checkable = true),
            node(id = 3, text = OpenWlan.SWITCH_TEXT, parentId = 4),
            node(id = 4, clickable = true),
        )

        assertEquals(ProcedureStep.TapNode(4), procedure.nextStep(observation))
    }

    @Test
    fun switchWithoutAnyClickableRowIsUnexpectedScreen() {
        val observation = observation(
            node(id = 1, text = OpenWlan.TITLE_TEXT),
            node(id = 2, resourceId = OpenWlan.SWITCH_ID, checked = false, checkable = true),
        )

        assertEquals(ProcedureStep.UnexpectedScreen, atWlanPage().nextStep(observation))
    }

    @Test
    fun finalStepNeedsTitleAndSwitch() {
        val procedure = atWlanPage()
        procedure.nextStep(internetPage(checked = false))

        assertEquals(ProcedureStep.Complete, procedure.nextStep(internetPage(checked = true)))
        assertEquals(
            ProcedureStep.UnexpectedScreen,
            atWlanPage().nextStep(observation(node(id = 1, text = OpenWlan.TITLE_TEXT))),
        )
    }

    /** 步号 1 / 2 的选择器：文字节点在没有 clickable 祖先时跳过。 */
    @Test
    fun textRowWithoutClickableAncestorIsSkipped() {
        val withoutRow = observation(node(id = 1, text = OpenWlan.NETWORK_TEXT))
        val withLaterRow = observation(
            node(id = 1, text = OpenWlan.NETWORK_TEXT),
            node(id = 2, text = OpenWlan.NETWORK_TEXT, clickable = true),
        )
        val procedure = OpenWlan()
        procedure.nextStep(observation())

        assertEquals(ProcedureStep.UnexpectedScreen, procedure.nextStep(withoutRow))
        assertEquals(ProcedureStep.TapNode(2), procedure.nextStep(withLaterRow))
    }

    @Test
    fun contentDescriptionMatchesLikeText() {
        val procedure = OpenWlan()
        procedure.nextStep(observation())
        val page = observation(
            node(id = 1, clickable = true),
            node(id = 2, contentDescription = OpenWlan.NETWORK_TEXT, parentId = 1),
        )

        assertEquals(ProcedureStep.TapNode(1), procedure.nextStep(page))
    }

    private fun atWlanPage(): OpenWlan {
        val procedure = OpenWlan()
        procedure.nextStep(observation())
        procedure.nextStep(settingsHome())
        procedure.nextStep(networkPage())
        return procedure
    }

    private fun settingsHome() = observation(
        node(id = 1, clickable = true),
        node(id = 2, text = OpenWlan.NETWORK_TEXT, parentId = 1),
    )

    private fun networkPage() = observation(
        node(id = 1, clickable = true),
        node(id = 2, text = OpenWlan.INTERNET_TEXT, parentId = 1),
    )

    /** 标题、开关和开关行。开关本身不可点，行是它的父节点。 */
    private fun internetPage(checked: Boolean) = observation(
        node(id = 1, text = OpenWlan.TITLE_TEXT),
        node(id = 2, resourceId = OpenWlan.SWITCH_ID, checked = checked, checkable = true, parentId = 3),
        node(id = 3, clickable = true, parentId = 1),
    )

    private fun observation(vararg nodes: ScreenNode) = Observation(1, nodes.toList())

    private fun node(
        id: Int,
        text: String? = null,
        contentDescription: String? = null,
        resourceId: String? = null,
        clickable: Boolean = false,
        checkable: Boolean = false,
        checked: Boolean = false,
        parentId: Int? = null,
    ) = ScreenNode(
        id = id,
        text = text,
        resourceId = resourceId,
        bounds = Bounds(0, id * 10, 100, id * 10 + 5),
        clickable = clickable,
        checkable = checkable,
        checked = checked,
        editable = false,
        focused = false,
        selected = false,
        enabled = true,
        password = false,
        packageName = OpenWlan.SETTINGS_PACKAGE,
        contentDescription = contentDescription,
        parentId = parentId,
    )
}
