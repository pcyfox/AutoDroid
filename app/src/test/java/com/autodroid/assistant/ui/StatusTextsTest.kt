package com.autodroid.assistant.ui

import com.autodroid.assistant.R
import com.autodroid.assistant.data.ApiKeyState
import com.autodroid.assistant.probe.A11yConfirmationState
import com.autodroid.assistant.probe.DeviceStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StatusTextsTest {

    @Test
    fun checking() {
        val texts = statusTexts(
            DeviceStatus.Checking,
            A11yConfirmationState.Unconfirmed,
            ApiKeyState.NotSaved,
            2,
            PACKAGE_NAME,
        )

        assertEquals(R.string.status_checking, texts.root)
        assertEquals(R.string.status_unchecked, texts.selinux)
        assertEquals(R.string.a11y_state_unconfirmed, texts.a11y)
        assertEquals(R.string.status_checking_description, texts.description)
        assertNull(texts.descriptionArg)
        assertNull(texts.a11yDescription)
        assertEquals(R.string.status_not_saved, texts.apiKey)
        assertNull(texts.apiKeyDescription)
        assertEquals(R.string.status_apps_count, texts.verifiedApps)
        assertEquals(2, texts.verifiedAppsArg)
        assertNull(texts.verifiedAppsDescription)
    }

    @Test
    fun availableUnconfirmed() {
        val texts = statusTexts(
            DeviceStatus.Available,
            A11yConfirmationState.Unconfirmed,
            ApiKeyState.NotSaved,
            2,
            PACKAGE_NAME,
        )

        assertEquals(R.string.status_available, texts.root)
        assertEquals(R.string.status_enforcing, texts.selinux)
        assertEquals(R.string.a11y_state_unconfirmed, texts.a11y)
        assertNull(texts.description)
        assertEquals(R.string.a11y_unconfirmed_message, texts.a11yDescription)
        assertEquals(R.string.status_not_saved, texts.apiKey)
        assertEquals(R.string.api_key_missing_message, texts.apiKeyDescription)
        assertEquals(R.string.status_apps_count, texts.verifiedApps)
        assertEquals(2, texts.verifiedAppsArg)
        assertNull(texts.verifiedAppsDescription)
    }

    @Test
    fun availableFailed() {
        val texts = statusTexts(
            DeviceStatus.Available,
            A11yConfirmationState.Failed,
            ApiKeyState.Saved,
            1,
            PACKAGE_NAME,
        )

        assertEquals(R.string.a11y_state_failed, texts.a11y)
        assertEquals(R.string.a11y_failed_message, texts.a11yDescription)
        assertEquals(R.string.status_saved, texts.apiKey)
        assertNull(texts.apiKeyDescription)
        assertEquals(1, texts.verifiedAppsArg)
    }

    @Test
    fun availableConfirmedHasNoA11yDescription() {
        val texts = statusTexts(
            DeviceStatus.Available,
            A11yConfirmationState.Confirmed,
            ApiKeyState.Saved,
            3,
            PACKAGE_NAME,
        )

        assertEquals(R.string.a11y_state_confirmed, texts.a11y)
        assertNull(texts.a11yDescription)
        assertEquals(R.string.status_saved, texts.apiKey)
        assertNull(texts.apiKeyDescription)
        assertEquals(R.string.status_apps_count, texts.verifiedApps)
        assertEquals(3, texts.verifiedAppsArg)
        assertNull(texts.verifiedAppsDescription)
    }

    @Test
    fun availableNotSavedAndNoVerifiedAppsShowsBothMessages() {
        val texts = statusTexts(
            DeviceStatus.Available,
            A11yConfirmationState.Confirmed,
            ApiKeyState.NotSaved,
            0,
            PACKAGE_NAME,
        )

        assertEquals(R.string.status_not_saved, texts.apiKey)
        assertEquals(R.string.api_key_missing_message, texts.apiKeyDescription)
        assertEquals(R.string.status_apps_count, texts.verifiedApps)
        assertEquals(0, texts.verifiedAppsArg)
        assertEquals(R.string.verified_apps_missing_message, texts.verifiedAppsDescription)
    }

    @Test
    fun noRoot() {
        val texts = statusTexts(
            DeviceStatus.NoRoot,
            A11yConfirmationState.Unconfirmed,
            ApiKeyState.NotSaved,
            0,
            PACKAGE_NAME,
        )

        assertEquals(R.string.status_unavailable, texts.root)
        assertEquals(R.string.status_unchecked, texts.selinux)
        assertEquals(R.string.a11y_state_unconfirmed, texts.a11y)
        assertEquals(R.string.no_root_message, texts.description)
        assertEquals(PACKAGE_NAME, texts.descriptionArg)
        assertNull(texts.a11yDescription)
        assertEquals(R.string.status_not_saved, texts.apiKey)
        assertNull(texts.apiKeyDescription)
        assertEquals(0, texts.verifiedAppsArg)
        assertNull(texts.verifiedAppsDescription)
    }

    @Test
    fun selinuxNotEnforcing() {
        val texts = statusTexts(
            DeviceStatus.SelinuxNotEnforcing,
            A11yConfirmationState.Failed,
            ApiKeyState.NotSaved,
            0,
            PACKAGE_NAME,
        )

        assertEquals(R.string.status_available, texts.root)
        assertEquals(R.string.status_unavailable, texts.selinux)
        assertEquals(R.string.a11y_state_failed, texts.a11y)
        assertEquals(R.string.selinux_not_enforcing_message, texts.description)
        assertNull(texts.descriptionArg)
        assertNull(texts.a11yDescription)
        assertNull(texts.apiKeyDescription)
        assertNull(texts.verifiedAppsDescription)
    }

    private companion object {
        const val PACKAGE_NAME = "com.autodroid.assistant"
    }
}
