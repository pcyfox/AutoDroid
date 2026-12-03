package com.autodroid.assistant.exec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VolumeParseTest {

    @Test
    fun multiLineOutputUsesTheRangeLine() {
        val stdout = """
            [V] will control stream=3 (STREAM_MUSIC)
            [V] will get volume
            [V] Connecting to AudioService
            [V] volume is 0 in range [0..25]
        """.trimIndent()

        assertEquals(VolumeLevel(0, 0, 25), parseVolume(stdout))
    }

    @Test
    fun fifteenStepRangeIsParsed() {
        assertEquals(VolumeLevel(7, 0, 15), parseVolume("[V] volume is 7 in range [0..15]"))
    }

    @Test
    fun lastMatchWins() {
        val stdout = "[V] volume is 3 in range [0..15]\n[V] volume is 5 in range [0..25]"

        assertEquals(VolumeLevel(5, 0, 25), parseVolume(stdout))
    }

    @Test
    fun boundariesAreLegal() {
        assertEquals(VolumeLevel(0, 0, 25), parseVolume("volume is 0 in range [0..25]"))
        assertEquals(VolumeLevel(25, 0, 25), parseVolume("volume is 25 in range [0..25]"))
    }

    @Test
    fun missingRangeReturnsNull() {
        assertNull(parseVolume("[V] volume is 0"))
        assertNull(parseVolume(""))
        assertNull(parseVolume("volume is 0 in range [0..25"))
    }

    @Test
    fun invertedRangeReturnsNull() {
        assertNull(parseVolume("volume is 3 in range [5..1]"))
    }

    @Test
    fun currentOutsideRangeReturnsNull() {
        assertNull(parseVolume("volume is 26 in range [0..25]"))
        assertNull(parseVolume("volume is 0 in range [1..25]"))
    }
}
