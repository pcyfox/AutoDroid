package com.autodroid.assistant.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.security.KeyStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** 真实 Keystore 加临时目录：保存、读取、清除、坏密文、缺别名和错别名。 */
@RunWith(AndroidJUnit4::class)
class ApiKeyStoreDeviceTest {

    @Rule
    @JvmField
    val folder = TemporaryFolder()

    @Before
    fun removeLeftoverAliases() {
        check(TEST_ALIAS != LocalData.KEYSTORE_ALIAS)
        check(OTHER_ALIAS != LocalData.KEYSTORE_ALIAS)
        AndroidKeystoreAliasEraser().erase(TEST_ALIAS)
        AndroidKeystoreAliasEraser().erase(OTHER_ALIAS)
    }

    @After
    fun removeTestAliases() {
        AndroidKeystoreAliasEraser().erase(TEST_ALIAS)
        AndroidKeystoreAliasEraser().erase(OTHER_ALIAS)
    }

    @Test
    fun saveLoadAndClearWithRealKeystore() = runBlocking {
        val store = store(folder.root)
        val key = "sk-test-device-roundtrip"
        val keyBytes = key.toByteArray(Charsets.UTF_8)

        assertTrue(store.save(key))
        val file = keyFile(folder.root)
        assertTrue(file.isFile)
        assertFalse(contains(file.readBytes(), keyBytes))
        assertArrayEquals(keyBytes, store.load())
        assertEquals(ApiKeyState.Saved, store.state.value)

        assertTrue(store.clear())
        assertFalse(file.exists())
        assertFalse(containsAlias(TEST_ALIAS))
        assertEquals(ApiKeyState.NotSaved, store.state.value)
        assertTrue(store.clear())
    }

    @Test
    fun badCiphertextReturnsNullAndCanBeOverwritten() = runBlocking {
        val store = store(folder.root)
        assertTrue(store.save("sk-test-old-ciphertext"))
        keyFile(folder.root).writeBytes(ByteArray(64) { (it * 13 + 7).toByte() })

        assertNull(store.load())
        assertEquals(ApiKeyState.Saved, store.state.value)

        assertTrue(store.save("sk-test-new-after-bad"))
        assertEquals("sk-test-new-after-bad", String(store.load()!!, Charsets.UTF_8))
    }

    @Test
    fun missingAliasDoesNotGenerateAndSaveRecovers() = runBlocking {
        val store = store(folder.root)
        assertTrue(store.save("sk-test-old-alias"))
        val oldBytes = keyFile(folder.root).readBytes()
        AndroidKeystoreAliasEraser().erase(TEST_ALIAS)

        assertNull(store.load())
        assertFalse(containsAlias(TEST_ALIAS))

        assertTrue(store.save("sk-test-new-alias"))
        assertTrue(containsAlias(TEST_ALIAS))
        assertEquals("sk-test-new-alias", String(store.load()!!, Charsets.UTF_8))
        assertFalse(keyFile(folder.root).readBytes().contentEquals(oldBytes))
        assertFalse(contains(keyFile(folder.root).readBytes(), "sk-test-old-alias".toByteArray()))
    }

    @Test
    fun wrongAliasReturnsNullAndDoesNotGenerateAlias() = runBlocking {
        val writer = store(folder.root, TEST_ALIAS)
        val reader = store(folder.root, OTHER_ALIAS)
        assertTrue(writer.save("sk-test-wrong-alias"))
        val before = keyFile(folder.root).readBytes()

        assertNull(reader.load())
        assertFalse(containsAlias(OTHER_ALIAS))
        assertArrayEquals(before, keyFile(folder.root).readBytes())
    }

    private fun store(root: File, alias: String = TEST_ALIAS): ApiKeyStore =
        ApiKeyStore(root, AndroidKeystoreKeyProtector(alias), Dispatchers.IO)

    private fun keyFile(root: File): File =
        File(File(root, LocalData.SECRETS_DIR), LocalData.API_KEY_FILE)

    private fun containsAlias(alias: String): Boolean {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return keyStore.containsAlias(alias)
    }

    private fun contains(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > haystack.size) return false
        for (start in 0..haystack.size - needle.size) {
            var match = true
            for (index in needle.indices) {
                if (haystack[start + index] != needle[index]) {
                    match = false
                    break
                }
            }
            if (match) return true
        }
        return false
    }

    private companion object {
        const val TEST_ALIAS = "autodroid_api_key_test"
        const val OTHER_ALIAS = "autodroid_api_key_test_other"
    }
}
