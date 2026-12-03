package com.autodroid.assistant.exec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VerifiedAppsTest {

    @Test
    fun listHasExactlyTwoUniquePackages() {
        assertEquals(2, VerifiedApps.packages.size)
        assertEquals(VerifiedApps.packages.size, VerifiedApps.packages.toSet().size)
        VerifiedApps.packages.forEach { name ->
            assertValidPackage(name)
        }
    }

    @Test
    fun listContainsClockAndAutoDroid() {
        assertEquals(
            listOf("com.google.android.deskclock", "com.autodroid.assistant"),
            VerifiedApps.packages,
        )
    }

    @Test
    fun listExcludesSettingsLauncherAndCalculator() {
        listOf(
            "com.android.settings",
            "bitpit.launcher",
            "com.google.android.calculator",
        ).forEach { name ->
            assertNull(name, VerifiedApps.verifiedPackage(name))
        }
    }

    @Test
    fun verifiedPackageReturnsTheListedString() {
        VerifiedApps.packages.forEach { name ->
            assertEquals(name, VerifiedApps.verifiedPackage(name))
        }
        assertNull(VerifiedApps.verifiedPackage("COM.GOOGLE.ANDROID.DESKCLOCK"))
        assertNull(VerifiedApps.verifiedPackage("com.google.android"))
    }

    private fun assertValidPackage(name: String) {
        assertEquals(
            "$name is not a valid package name",
            true,
            name.matches(Regex("""[a-z0-9_]+(\.[a-z0-9_]+)+""")),
        )
    }
}
