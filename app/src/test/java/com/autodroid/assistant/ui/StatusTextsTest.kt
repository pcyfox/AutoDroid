package com.autodroid.assistant.ui

import com.autodroid.assistant.R
import com.autodroid.assistant.probe.DeviceStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StatusTextsTest {

    @Test
    fun checking() {
        val texts = statusTexts(DeviceStatus.Checking, PACKAGE_NAME)

        assertEquals(R.string.status_checking, texts.root)
        assertEquals(R.string.status_unchecked, texts.selinux)
        assertEquals(R.string.status_checking_description, texts.description)
        assertNull(texts.descriptionArg)
    }

    @Test
    fun available() {
        val texts = statusTexts(DeviceStatus.Available, PACKAGE_NAME)

        assertEquals(R.string.status_available, texts.root)
        assertEquals(R.string.status_enforcing, texts.selinux)
        assertNull(texts.description)
        assertNull(texts.descriptionArg)
    }

    @Test
    fun noRoot() {
        val texts = statusTexts(DeviceStatus.NoRoot, PACKAGE_NAME)

        assertEquals(R.string.status_unavailable, texts.root)
        assertEquals(R.string.status_unchecked, texts.selinux)
        assertEquals(R.string.no_root_message, texts.description)
        assertEquals(PACKAGE_NAME, texts.descriptionArg)
    }

    @Test
    fun selinuxNotEnforcing() {
        val texts = statusTexts(DeviceStatus.SelinuxNotEnforcing, PACKAGE_NAME)

        assertEquals(R.string.status_available, texts.root)
        assertEquals(R.string.status_unavailable, texts.selinux)
        assertEquals(R.string.selinux_not_enforcing_message, texts.description)
        assertNull(texts.descriptionArg)
    }

    private companion object {
        const val PACKAGE_NAME = "com.autodroid.assistant"
    }
}
