package com.autodroid.assistant.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskBudgetTest {

    @Test
    fun observationLimitAllowsTwentySeven() {
        val budget = TaskBudget()
        repeat(TaskBudget.OBSERVATION_LIMIT - 1) { budget.recordObservation() }

        assertTrue(budget.canObserve())
        budget.recordObservation()
        assertEquals(27, budget.observations)
        assertFalse(budget.canObserve())
        // 超限后计数不越界
        assertFalse(budget.canObserve())
        assertEquals(27, budget.observations)
    }

    @Test
    fun actionLimitAllowsTwentyFour() {
        val budget = TaskBudget()
        repeat(TaskBudget.ACTION_LIMIT - 1) { budget.recordAction() }

        assertTrue(budget.canAct())
        budget.recordAction()
        assertEquals(24, budget.actions)
        assertFalse(budget.canAct())
        assertEquals(24, budget.actions)
    }

    @Test
    fun defaultLimitsAreTwentySevenAndTwentyFour() {
        val budget = TaskBudget()

        assertEquals(27, budget.observationLimit)
        assertEquals(24, budget.actionLimit)
        assertEquals(0, budget.observations)
        assertEquals(0, budget.actions)
    }

    @Test
    fun customLimitsAreUsed() {
        val budget = TaskBudget(observationLimit = 2, actionLimit = 1)
        budget.recordObservation()
        budget.recordAction()

        assertTrue(budget.canObserve())
        assertFalse(budget.canAct())
    }
}
