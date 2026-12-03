package com.autodroid.assistant.probe

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class A11yConfirmationTest {

    @Test
    fun missingOrBlankTextIsUnconfirmed() {
        assertNull(parseConfirmation(null))
        assertNull(parseConfirmation(""))
        assertNull(parseConfirmation("   "))
        assertEquals(A11yConfirmationState.Unconfirmed, confirmationState(null, BUILD))
        assertEquals(A11yConfirmationState.Unconfirmed, confirmationState("", BUILD))
    }

    @Test
    fun brokenJsonIsUnconfirmed() {
        assertNull(parseConfirmation("{not json"))
        assertEquals(A11yConfirmationState.Unconfirmed, confirmationState("{not json", BUILD))
    }

    @Test
    fun missingBuildIsUnconfirmed() {
        val text = recordJson(omit = "build")

        assertNull(parseConfirmation(text))
        assertEquals(A11yConfirmationState.Unconfirmed, confirmationState(text, BUILD))
    }

    @Test
    fun missingEachBooleanIsUnconfirmed() {
        for (key in BOOLEAN_KEYS) {
            val text = recordJson(omit = key)

            assertNull("missing $key", parseConfirmation(text))
            assertEquals(
                "missing $key",
                A11yConfirmationState.Unconfirmed,
                confirmationState(text, BUILD),
            )
        }
    }

    @Test
    fun booleanAsStringIsUnconfirmed() {
        for (key in BOOLEAN_KEYS) {
            val text = recordJson(stringBoolean = key)

            assertNull("string $key", parseConfirmation(text))
            assertEquals(
                "string $key",
                A11yConfirmationState.Unconfirmed,
                confirmationState(text, BUILD),
            )
        }
    }

    @Test
    fun missingConfirmedAtIsUnconfirmed() {
        val text = recordJson(omit = "confirmedAt")

        assertNull(parseConfirmation(text))
        assertEquals(A11yConfirmationState.Unconfirmed, confirmationState(text, BUILD))
    }

    @Test
    fun unparsableConfirmedAtIsUnconfirmed() {
        for (value in listOf("not-a-time", "2026-12-03T10:00:00")) {
            val text = recordJson(confirmedAt = value)

            assertNull(value, parseConfirmation(text))
            assertEquals(
                value,
                A11yConfirmationState.Unconfirmed,
                confirmationState(text, BUILD),
            )
        }
    }

    @Test
    fun extraKeyIsIgnored() {
        val text = JSONObject(recordJson())
            .put("extra", "ignored")
            .toString()

        val parsed = parseConfirmation(text)

        assertEquals(record(), parsed)
        assertEquals(A11yConfirmationState.Confirmed, confirmationState(text, BUILD))
    }

    @Test
    fun buildMismatchIsUnconfirmedEvenWhenAllTrue() {
        val text = recordJson(build = "CP3A.261005.000")

        assertEquals(A11yConfirmationState.Unconfirmed, confirmationState(text, BUILD))
    }

    @Test
    fun buildMatchAndAllTrueIsConfirmed() {
        val text = recordJson()

        assertEquals(A11yConfirmationState.Confirmed, confirmationState(text, BUILD))
    }

    @Test
    fun buildMismatchIsUnconfirmedEvenWhenFailed() {
        val text = recordJson(build = "other", coexists = false)

        assertEquals(A11yConfirmationState.Unconfirmed, confirmationState(text, BUILD))
    }

    @Test
    fun onlyAllTrueIsConfirmed() {
        for (mask in 0 until 8) {
            val record = record(
                coexists = mask and 1 != 0,
                launcher = mask and 2 != 0,
                writes = mask and 4 != 0,
            )
            val expected = if (record.allPassed) {
                A11yConfirmationState.Confirmed
            } else {
                A11yConfirmationState.Failed
            }

            assertEquals(
                "mask $mask",
                expected,
                confirmationState(encodeConfirmation(record), BUILD),
            )
        }
    }

    @Test
    fun encodeWritesExactlyTheFiveKeys() {
        val json = JSONObject(encodeConfirmation(record()))

        assertEquals(
            setOf(
                "build",
                "coexistsWithScene",
                "readsLauncherNodes",
                "writesChineseText",
                "confirmedAt",
            ),
            json.keys().asSequence().toSet(),
        )
    }

    @Test
    fun encodeThenParseRoundTrips() {
        for (mask in 0 until 8) {
            val record = record(
                coexists = mask and 1 != 0,
                launcher = mask and 2 != 0,
                writes = mask and 4 != 0,
            )

            assertEquals(record, parseConfirmation(encodeConfirmation(record)))
        }
        assertTrue(record().allPassed)
    }

    private fun record(
        coexists: Boolean = true,
        launcher: Boolean = true,
        writes: Boolean = true,
    ): A11yConfirmation = A11yConfirmation(
        build = BUILD,
        coexistsWithScene = coexists,
        readsLauncherNodes = launcher,
        writesChineseText = writes,
        confirmedAt = CONFIRMED_AT,
    )

    /** 按需删键或把某个布尔改成字符串，其他键保持正确。 */
    private fun recordJson(
        build: String = BUILD,
        coexists: Boolean = true,
        omit: String? = null,
        stringBoolean: String? = null,
        confirmedAt: String = CONFIRMED_AT,
    ): String {
        val json = JSONObject()
            .put("build", build)
            .put("coexistsWithScene", coexists)
            .put("readsLauncherNodes", true)
            .put("writesChineseText", true)
            .put("confirmedAt", confirmedAt)
        if (stringBoolean != null) json.put(stringBoolean, "true")
        if (omit != null) json.remove(omit)
        return json.toString()
    }

    private companion object {
        const val BUILD = "CP3A.261005.005"
        const val CONFIRMED_AT = "2026-12-03T10:00:00+08:00"
        val BOOLEAN_KEYS = listOf(
            "coexistsWithScene",
            "readsLauncherNodes",
            "writesChineseText",
        )
    }
}
