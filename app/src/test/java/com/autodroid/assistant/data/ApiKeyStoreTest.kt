package com.autodroid.assistant.data

import java.io.File
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ApiKeyStoreTest {

    @Rule
    @JvmField
    val folder = TemporaryFolder()

    @Test
    fun saveLoadAndState() = runBlocking {
        val root = folder.root
        val protector = FakeProtector()
        val store = store(root, protector)
        val key = "sk-test-roundtrip"

        assertTrue(store.save(key))

        val file = keyFile(root)
        assertTrue(file.isFile)
        assertEquals(key, String(store.load()!!, Charsets.UTF_8))
        assertEquals(ApiKeyState.Saved, store.state.value)
        assertFalse(tempFile(root).exists())
    }

    @Test
    fun overwriteReplacesOldCiphertext() = runBlocking {
        val root = folder.root
        val store = store(root, FakeProtector())

        assertTrue(store.save("sk-test-first"))
        val oldBytes = keyFile(root).readBytes()
        assertTrue(store.save("sk-test-second"))

        assertEquals("sk-test-second", String(store.load()!!, Charsets.UTF_8))
        val newBytes = keyFile(root).readBytes()
        assertFalse(oldBytes.contentEquals(newBytes))
        assertFalse(contains(newBytes, "sk-test-first".toByteArray()))
        assertEquals(1, File(root, LocalData.SECRETS_DIR).listFiles()!!.size)
        assertEquals(ApiKeyState.Saved, store.state.value)
    }

    @Test
    fun clearIsIdempotent() = runBlocking {
        val root = folder.root
        val protector = FakeProtector()
        val store = store(root, protector)
        assertTrue(store.save("sk-test-clear"))

        assertTrue(store.clear())
        assertFalse(keyFile(root).exists())
        assertEquals(ApiKeyState.NotSaved, store.state.value)
        assertEquals(1, protector.eraseCalls)

        assertTrue(store.clear())
        assertEquals(ApiKeyState.NotSaved, store.state.value)
        assertEquals(2, protector.eraseCalls)
    }

    @Test
    fun clearMissingFilesSucceeds() = runBlocking {
        val root = folder.root
        val store = store(root, FakeProtector())

        assertTrue(store.clear())

        assertEquals(ApiKeyState.NotSaved, store.state.value)
        assertFalse(File(root, LocalData.SECRETS_DIR).exists())
    }

    @Test
    fun clearDoesNotEraseAliasWhenFileDeletionFails() = runBlocking {
        val root = folder.root
        val protector = FakeProtector()
        val store = store(root, protector)
        assertTrue(store.save("sk-test-undeletable"))
        val directory = File(root, LocalData.SECRETS_DIR)
        assertTrue(directory.setWritable(false, false))

        try {
            assertFalse(store.clear())

            assertEquals(0, protector.eraseCalls)
            assertTrue(keyFile(root).isFile)
            assertEquals(ApiKeyState.Saved, store.state.value)
        } finally {
            directory.setWritable(true, false)
        }
    }

    @Test
    fun clearReportsAliasFailureAfterFileIsGone() = runBlocking {
        val root = folder.root
        val protector = FakeProtector(eraseFails = true)
        val store = store(root, protector)
        assertTrue(store.save("sk-test-clear-failure"))

        assertFalse(store.clear())

        assertFalse(keyFile(root).exists())
        assertEquals(ApiKeyState.NotSaved, store.state.value)
        assertEquals(1, protector.eraseCalls)
    }

    @Test
    fun missingFileReturnsNullAndDoesNotCreateAnything() = runBlocking {
        val root = folder.root
        val store = store(root, FakeProtector())

        assertNull(store.load())
        store.refresh()

        assertEquals(ApiKeyState.NotSaved, store.state.value)
        assertFalse(File(root, LocalData.SECRETS_DIR).exists())
    }

    @Test
    fun badFilesReturnNullButStateStillSeesTheFile() = runBlocking {
        val root = folder.root
        val store = store(root, FakeProtector())
        val cases = listOf(
            "version" to byteArrayOf(0x02, 12) + ByteArray(12) + ByteArray(16),
            "zero iv" to byteArrayOf(0x01, 0) + ByteArray(16),
            "too short" to byteArrayOf(0x01, 12) + ByteArray(10),
            "truncated tag" to byteArrayOf(0x01, 12) + ByteArray(12) + ByteArray(15),
            "random" to (byteArrayOf(0x01, 12) + ByteArray(16) { (it * 7).toByte() }),
            "oversize" to ByteArray(64 * 1024 + 1).also { it[0] = 0x01; it[1] = 12 },
        )

        for ((name, bytes) in cases) {
            writeRaw(root, bytes)
            assertNull(name, store.load())
            store.refresh()
            assertEquals(name, ApiKeyState.Saved, store.state.value)
        }
    }

    @Test
    fun wrongKeyReturnsNullAndLeavesFileAlone() = runBlocking {
        val root = folder.root
        val writer = store(root, FakeProtector(seed = 1))
        val reader = store(root, FakeProtector(seed = 2))
        assertTrue(writer.save("sk-test-wrong-key"))
        val before = keyFile(root).readBytes()

        assertNull(reader.load())

        assertArrayEquals(before, keyFile(root).readBytes())
        reader.refresh()
        assertEquals(ApiKeyState.Saved, reader.state.value)
    }

    @Test
    fun encryptFailureKeepsOldFile() = runBlocking {
        val root = folder.root
        val protector = FakeProtector()
        val store = store(root, protector)
        assertTrue(store.save("sk-test-old"))
        val before = keyFile(root).readBytes()

        protector.encryptFails = true
        assertFalse(store.save("sk-test-new"))

        assertArrayEquals(before, keyFile(root).readBytes())
        assertFalse(tempFile(root).exists())
        assertEquals(ApiKeyState.Saved, store.state.value)
    }

    @Test
    fun writeFailureKeepsOldFile() = runBlocking {
        val root = folder.root
        val store = store(root, FakeProtector())
        assertTrue(store.save("sk-test-old"))
        val before = keyFile(root).readBytes()
        val directory = File(root, LocalData.SECRETS_DIR)
        assertTrue(directory.setWritable(false, false))

        try {
            assertFalse(store.save("sk-test-new"))
            assertArrayEquals(before, keyFile(root).readBytes())
            assertFalse(tempFile(root).exists())
            assertEquals(ApiKeyState.Saved, store.state.value)
        } finally {
            directory.setWritable(true, false)
        }
    }

    @Test
    fun rejectsEmptyAndOversizedKeys() = runBlocking {
        val root = folder.root
        val store = store(root, FakeProtector())

        assertFalse(store.save(""))
        assertFalse(store.save("   "))
        assertFalse(store.save("a".repeat(4097)))

        assertEquals(ApiKeyState.NotSaved, store.state.value)
        assertFalse(File(root, LocalData.SECRETS_DIR).exists())
    }

    @Test
    fun trimsKeyBeforeSaving() = runBlocking {
        val root = folder.root
        val store = store(root, FakeProtector())

        assertTrue(store.save("  sk-test-trim  "))

        assertEquals("sk-test-trim", String(store.load()!!, Charsets.UTF_8))
    }

    @Test
    fun fileFormatHasVersionLengthAndNoPlaintext() = runBlocking {
        val root = folder.root
        val store = store(root, FakeProtector())
        val key = "sk-test-format"
        assertTrue(store.save(key))

        val bytes = keyFile(root).readBytes()
        assertEquals(0x01.toByte(), bytes[0])
        val ivLength = bytes[1].toInt() and 0xFF
        assertTrue(ivLength in 1..32)
        assertEquals(2 + ivLength + key.toByteArray().size + 16, bytes.size)
        assertFalse(contains(bytes, key.toByteArray()))
    }

    @Test
    fun operationsCompleteWithoutReentrantLock() = runBlocking {
        val root = folder.root
        val store = store(root, FakeProtector())

        withTimeout(2_000) { assertTrue(store.save("sk-test-lock")) }
        assertEquals(ApiKeyState.Saved, store.state.value)
        withTimeout(2_000) { assertTrue(store.clear()) }
        assertEquals(ApiKeyState.NotSaved, store.state.value)
    }

    private fun store(root: File, protector: FakeProtector): ApiKeyStore =
        ApiKeyStore(root, protector, ioDispatcher = kotlinx.coroutines.Dispatchers.Unconfined)

    private fun keyFile(root: File): File =
        File(File(root, LocalData.SECRETS_DIR), LocalData.API_KEY_FILE)

    private fun tempFile(root: File): File =
        File(File(root, LocalData.SECRETS_DIR), "${LocalData.API_KEY_FILE}.tmp")

    private fun writeRaw(root: File, bytes: ByteArray) {
        val file = keyFile(root)
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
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

    /** JVM 上用内存密钥做 AES-GCM，只覆盖文件格式和状态，不接触 Android Keystore。 */
    private class FakeProtector(
        seed: Int = 1,
        var encryptFails: Boolean = false,
        var eraseFails: Boolean = false,
    ) : KeyProtector {
        private val key: SecretKey = SecretKeySpec(
            ByteArray(32) { (it + seed).toByte() },
            "AES",
        )

        var eraseCalls = 0

        override fun encrypt(plaintext: ByteArray): EncryptedKey? {
            if (encryptFails) return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            return EncryptedKey(cipher.iv, cipher.doFinal(plaintext))
        }

        override fun decrypt(encrypted: EncryptedKey): ByteArray? {
            return try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    key,
                    GCMParameterSpec(128, encrypted.iv),
                )
                cipher.doFinal(encrypted.ciphertext)
            } catch (e: Exception) {
                null
            }
        }

        override fun erase(): Boolean {
            eraseCalls++
            return !eraseFails
        }
    }
}
