package com.autodroid.assistant.exec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrightnessParseTest {

    @Test
    fun floatIsRounded() {
        assertEquals(55, parseBrightnessPercent("55.066006"))
        assertEquals(56, parseBrightnessPercent("55.5"))
        assertEquals(0, parseBrightnessPercent("0.0"))
        assertEquals(100, parseBrightnessPercent("100.0"))
    }

    @Test
    fun roundingEdgesStayInRange() {
        assertEquals(100, parseBrightnessPercent("100.4"))
        assertEquals(0, parseBrightnessPercent("-0.4"))
    }

    @Test
    fun invalidReadingsReturnNull() {
        assertNull(parseBrightnessPercent("101"))
        assertNull(parseBrightnessPercent("101.0"))
        assertNull(parseBrightnessPercent(""))
        assertNull(parseBrightnessPercent("NaN"))
        assertNull(parseBrightnessPercent("Infinity"))
        assertNull(parseBrightnessPercent("brightness"))
    }

    @Test
    fun modeParsesOnlyZeroAndOne() {
        assertEquals(BrightnessMode.Off, parseBrightnessMode("0"))
        assertEquals(BrightnessMode.On, parseBrightnessMode("1"))
        assertEquals(BrightnessMode.Off, parseBrightnessMode(" 0\n"))
        assertNull(parseBrightnessMode("null"))
        assertNull(parseBrightnessMode("2"))
        assertNull(parseBrightnessMode(""))
    }
}
