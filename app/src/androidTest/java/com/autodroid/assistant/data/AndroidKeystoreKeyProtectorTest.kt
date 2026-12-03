package com.autodroid.assistant.data

import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.security.KeyStore
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 真实 Keystore 的算法属性、StrongBox/TEE 落点和删除幂等。只用测试别名。 */
@RunWith(AndroidJUnit4::class)
class AndroidKeystoreKeyProtectorTest {

    @Before
    fun removeLeftoverTestAlias() {
        check(TEST_ALIAS != LocalData.KEYSTORE_ALIAS)
        AndroidKeystoreAliasEraser().erase(TEST_ALIAS)
    }

    @After
    fun removeTestAlias() {
        AndroidKeystoreAliasEraser().erase(TEST_ALIAS)
    }

    @Test
    fun encryptDecryptRoundTripAndEraseIsIdempotent() {
        val protector = AndroidKeystoreKeyProtector(TEST_ALIAS)
        val plaintext = "sk-test-protector-roundtrip".toByteArray(Charsets.UTF_8)

        val first = protector.encrypt(plaintext)!!
        assertArrayEquals(plaintext, protector.decrypt(first))
        val second = protector.encrypt(plaintext)!!
        assertFalse(first.iv.contentEquals(second.iv))
        assertArrayEquals(plaintext, protector.decrypt(second))

        assertTrue(protector.erase())
        assertFalse(containsAlias(TEST_ALIAS))
        assertTrue(protector.erase())
    }

    @Test
    fun keyHasExpectedPropertiesAndReportsSecurityLevel() {
        val protector = AndroidKeystoreKeyProtector(TEST_ALIAS)
        protector.encrypt("sk-test-properties".toByteArray(Charsets.UTF_8))

        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val key = keyStore.getKey(TEST_ALIAS, null) as SecretKey
        assertNull(key.encoded)
        val info = keyInfo(key)

        assertEquals(KeyProperties.KEY_ALGORITHM_AES, key.algorithm)
        assertEquals(256, info.keySize)
        assertTrue(info.blockModes.contains(KeyProperties.BLOCK_MODE_GCM))
        assertTrue(info.encryptionPaddings.contains(KeyProperties.ENCRYPTION_PADDING_NONE))
        assertFalse(info.isUserAuthenticationRequired)
        assertEquals(0, info.userAuthenticationValidityDurationSeconds)
        assertTrue(
            info.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX ||
                info.securityLevel == KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT,
        )
        Log.i(TAG, "securityLevel=${info.securityLevel}")
    }

    @Test
    fun forcedStrongBoxFailureFallsBackToTee() {
        val protector = AndroidKeystoreKeyProtector(
            TEST_ALIAS,
            forceStrongBoxUnavailable = true,
        )

        val plaintext = "sk-test-tee-fallback".toByteArray(Charsets.UTF_8)
        val encrypted = protector.encrypt(plaintext)!!
        assertArrayEquals(plaintext, protector.decrypt(encrypted))

        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val key = keyStore.getKey(TEST_ALIAS, null) as SecretKey
        val info = keyInfo(key)
        assertEquals(KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT, info.securityLevel)
        Log.i(TAG, "teeFallbackSecurityLevel=${info.securityLevel}")
    }

    private fun keyInfo(key: SecretKey): KeyInfo {
        return SecretKeyFactory.getInstance(key.algorithm, "AndroidKeyStore")
            .getKeySpec(key, KeyInfo::class.java) as KeyInfo
    }

    private fun containsAlias(alias: String): Boolean {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return keyStore.containsAlias(alias)
    }

    private companion object {
        const val TEST_ALIAS = "autodroid_api_key_test"
        const val TAG = "PR11KeyProtector"
    }
}
