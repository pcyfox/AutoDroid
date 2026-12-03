package com.autodroid.assistant.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StopControllerTest {

    @Test
    fun firstRequestSetsFlag() {
        val controller = StopController()

        assertTrue(controller.request(StopReason.UserStop))

        assertEquals(StopReason.UserStop, controller.reason.value)
    }

    @Test
    fun secondRequestIsIgnored() {
        val controller = StopController()

        assertTrue(controller.request(StopReason.UserStop))
        assertFalse(controller.request(StopReason.ScreenUnclear))

        assertEquals(StopReason.UserStop, controller.reason.value)
    }

    @Test
    fun clearAllowsAnotherRequest() {
        val controller = StopController()
        controller.request(StopReason.UserStop)

        controller.clear()

        assertNull(controller.reason.value)
        assertTrue(controller.request(StopReason.UserStop))
    }
}
