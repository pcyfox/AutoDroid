package com.autodroid.assistant.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.security.KeyStore
import javax.crypto.KeyGenerator
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidKeystoreAliasEraserTest {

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
    fun eraseRemovesTestAliasAndSecondCallSucceeds() {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            TEST_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        generator.init(spec)
        generator.generateKey()

        val before = KeyStore.getInstance("AndroidKeyStore")
        before.load(null)
        assertTrue(before.containsAlias(TEST_ALIAS))

        val eraser = AndroidKeystoreAliasEraser()
        assertTrue(eraser.erase(TEST_ALIAS))

        val after = KeyStore.getInstance("AndroidKeyStore")
        after.load(null)
        assertFalse(after.containsAlias(TEST_ALIAS))
        assertTrue(eraser.erase(TEST_ALIAS))
    }

    private companion object {
        const val TEST_ALIAS = "autodroid_pr3_keystore_test"
    }
}
