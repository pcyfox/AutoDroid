package com.autodroid.assistant.exec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ForegroundPackageTest {

    @Test
    fun rootPrefixIsParsedFromActivityRecord() {
        val stdout = "    topResumedActivity=ActivityRecord{186076421 u0 " +
            "com.google.android.deskclock/com.android.deskclock.DeskClock t564}"

        assertEquals("com.google.android.deskclock", parseForegroundPackage(stdout))
    }

    @Test
    fun shellPrefixIsParsedFromActivityRecord() {
        val stdout = "  ResumedActivity: ActivityRecord{123 u0 com.android.settings/.Settings t5}"

        assertEquals("com.android.settings", parseForegroundPackage(stdout))
    }

    @Test
    fun firstActivityRecordWins() {
        val stdout = "topResumedActivity=ActivityRecord{1 u0 com.android.settings/.Settings t5}\n" +
            "mResumedActivity=ActivityRecord{2 u0 com.google.android.deskclock/.DeskClock t6}"

        assertEquals("com.android.settings", parseForegroundPackage(stdout))
    }

    @Test
    fun nullTopResumedActivityIsUnavailable() {
        assertNull(parseForegroundPackage("topResumedActivity=null"))
    }

    @Test
    fun currentFocusLineIsNotUsed() {
        assertNull(
            parseForegroundPackage("mCurrentFocus=Window{1 u0 NotificationShade}"),
        )
    }

    @Test
    fun emptyOutputIsUnavailable() {
        assertNull(parseForegroundPackage(""))
        assertNull(parseForegroundPackage("  \n"))
    }

    @Test
    fun keyboardWindowDoesNotReplaceApplicationPackage() {
        val stdout = "topResumedActivity=ActivityRecord{9 u0 com.android.settings/.SubSettings t3}\n" +
            "mCurrentFocus=Window{4 u0 com.bytedance.android.doubaoime/.InputMethodService}"

        assertEquals("com.android.settings", parseForegroundPackage(stdout))
    }
}
