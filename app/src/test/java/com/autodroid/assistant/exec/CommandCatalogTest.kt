package com.autodroid.assistant.exec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandCatalogTest {

    @Test
    fun catalogContainsExactlyTheVerifiedCommands() {
        assertEquals(
            setOf(
                "press_home",
                "press_back",
                "press_recents",
                "press_enter",
                "tap",
                "swipe",
                "foreground_package",
                "resolve_activity",
                "start_activity",
                "open_settings",
                "read_brightness",
                "read_brightness_mode",
                "write_brightness",
                "read_volume",
                "write_volume",
            ),
            VerifiedCommands.all.map { it.id }.toSet(),
        )
    }

    @Test
    fun everyRecordUsesTheVerifiedBuild() {
        VerifiedCommands.all.forEach { record ->
            assertEquals(record.id, VerifiedCommands.VERIFIED_BUILD, record.verifiedBuild)
            assertTrue(record.id, record.commandLine.isNotBlank())
            assertFalse(record.id, record.commandLine.contains('\n'))
        }
    }

    @Test
    fun idsAreUnique() {
        val ids = VerifiedCommands.all.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun emptyStdoutFlagsMatchTheVerifiedTable() {
        val allowsEmpty = VerifiedCommands.all
            .filter { it.allowsEmptyStdout }
            .map { it.id }
            .toSet()

        assertEquals(
            setOf(
                "press_home",
                "press_back",
                "press_recents",
                "press_enter",
                "tap",
                "swipe",
                "write_brightness",
            ),
            allowsEmpty,
        )
    }

    @Test
    fun buildComparisonIsExact() {
        assertTrue(VerifiedCommands.isBuildVerified("CP3A.261005.005"))
        assertFalse(VerifiedCommands.isBuildVerified("CP3A.261005.006"))
        assertFalse(VerifiedCommands.isBuildVerified("CP3A.261005.00"))
        assertFalse(VerifiedCommands.isBuildVerified(""))
    }

    @Test
    fun rendersTapAndSwipe() {
        assertEquals(
            "input tap 540 1200",
            VerifiedCommands.tap.render(mapOf("x" to 540, "y" to 1200)),
        )
        assertEquals(
            "input swipe 540 1800 540 700 250",
            VerifiedCommands.swipe.render(
                mapOf("x1" to 540, "y1" to 1800, "x2" to 540, "y2" to 700, "durationMs" to 250),
            ),
        )
    }

    @Test
    fun rendersLaunchAndSettingsCommands() {
        assertEquals(
            "cmd package resolve-activity --brief com.google.android.deskclock",
            VerifiedCommands.resolveActivity.render(mapOf("package" to "com.google.android.deskclock")),
        )
        assertEquals(
            "am start -W -n com.google.android.deskclock/com.android.deskclock.DeskClock",
            VerifiedCommands.startActivity.render(
                mapOf("component" to "com.google.android.deskclock/com.android.deskclock.DeskClock"),
            ),
        )
        assertEquals(
            "am start -W -n com.autodroid.assistant/.ui.MainActivity",
            VerifiedCommands.startActivity.render(
                mapOf("component" to "com.autodroid.assistant/.ui.MainActivity"),
            ),
        )
        assertEquals(
            "am start -W -a android.settings.SETTINGS --activity-clear-top",
            VerifiedCommands.openSettings.render(emptyMap()),
        )
    }

    @Test
    fun rendersBrightnessAndVolumeWrites() {
        assertEquals(
            "cmd display set-brightness 40 --unit percentage",
            VerifiedCommands.writeBrightness.render(mapOf("value" to 40)),
        )
        assertEquals(
            "cmd media_session volume --stream 3 --set 1",
            VerifiedCommands.writeVolume.render(mapOf("value" to 1)),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun missingArgumentThrows() {
        VerifiedCommands.tap.render(mapOf("x" to 1))
    }

    @Test(expected = IllegalArgumentException::class)
    fun extraArgumentThrows() {
        VerifiedCommands.tap.render(mapOf("x" to 1, "y" to 2, "z" to 3))
    }

    @Test(expected = IllegalArgumentException::class)
    fun unsupportedValueTypeThrows() {
        VerifiedCommands.tap.render(mapOf("x" to 1L, "y" to 2))
    }

    @Test(expected = IllegalArgumentException::class)
    fun unknownStringIsNotAcceptedAsComponent() {
        VerifiedCommands.startActivity.render(mapOf("component" to "input tap 1 2"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun residualBraceThrows() {
        val broken = VerifiedCommand(
            id = "broken",
            commandLine = "input tap {x} {y",
            verifiedBuild = VerifiedCommands.VERIFIED_BUILD,
        )
        broken.render(mapOf("x" to 1, "y" to 2))
    }
}
