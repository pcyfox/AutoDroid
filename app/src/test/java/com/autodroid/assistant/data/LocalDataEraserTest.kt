package com.autodroid.assistant.data

import com.autodroid.assistant.log.OperationLog
import java.io.File
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalDataEraserTest {

    @Rule
    @JvmField
    val folder = TemporaryFolder()

    @Test
    fun eraseAllRemovesFixedDirectoriesOnly() = runBlocking {
        val root = folder.root
        write(root, "secrets/${LocalData.API_KEY_FILE}", "secret")
        write(root, "skills/verified_phrases.json", "{}")
        write(root, "logs/ops.jsonl", "line\n")
        write(root, "logs/ops.jsonl.tmp", "tmp\n")
        write(root, "a11y/confirmation.json", "{}")
        write(root, "a11y/confirmation.json.tmp", "tmp\n")
        write(root, "other.txt", "keep")
        val keystore = FakeKeystore()

        assertTrue(eraser(root, keystore).eraseAll())

        assertEquals(listOf(LocalData.KEYSTORE_ALIAS), keystore.aliases)
        assertFalse(File(root, "secrets").exists())
        assertFalse(File(root, "skills").exists())
        assertFalse(File(root, "logs").exists())
        assertFalse(File(root, "a11y").exists())
        assertEquals("keep", File(root, "other.txt").readText())
    }

    @Test
    fun keystoreExceptionStillDeletesTheOtherTargets() = runBlocking {
        val root = folder.root
        write(root, "secrets/${LocalData.API_KEY_FILE}", "secret")
        write(root, "skills/verified_phrases.json", "{}")
        write(root, "logs/ops.jsonl", "line\n")
        write(root, "a11y/confirmation.json", "{}")
        val keystore = FakeKeystore(failure = IOException("keystore down"))

        assertFalse(eraser(root, keystore).eraseAll())

        assertEquals(listOf(LocalData.KEYSTORE_ALIAS), keystore.aliases)
        assertFalse(File(root, "secrets").exists())
        assertFalse(File(root, "skills").exists())
        assertFalse(File(root, "logs").exists())
        assertFalse(File(root, "a11y").exists())
    }

    @Test
    fun keystoreRefusalStillDeletesTheOtherTargets() = runBlocking {
        val root = folder.root
        write(root, "secrets/${LocalData.API_KEY_FILE}", "secret")
        write(root, "skills/verified_phrases.json", "{}")
        write(root, "logs/ops.jsonl", "line\n")
        val keystore = FakeKeystore(result = false)

        assertFalse(eraser(root, keystore).eraseAll())

        assertFalse(File(root, "secrets").exists())
        assertFalse(File(root, "skills").exists())
        assertFalse(File(root, "logs").exists())
    }

    @Test
    fun savedKeyFileGoesWithSecretsDirectory() = runBlocking {
        val root = folder.root
        write(root, "secrets/${LocalData.API_KEY_FILE}", "ciphertext")
        write(root, "secrets/${LocalData.API_KEY_FILE}.tmp", "tmp")
        write(root, "other.txt", "keep")

        assertTrue(eraser(root, FakeKeystore()).eraseAll())

        assertFalse(File(root, "secrets").exists())
        assertEquals("keep", File(root, "other.txt").readText())
    }

    @Test
    fun deletesSecretsBeforeTheKeystoreAlias() = runBlocking {
        val root = folder.root
        write(root, "secrets/${LocalData.API_KEY_FILE}", "ciphertext")
        val keystore = FakeKeystore(onErase = { assertFalse(File(root, "secrets").exists()) })

        assertTrue(eraser(root, keystore).eraseAll())

        assertEquals(listOf(LocalData.KEYSTORE_ALIAS), keystore.aliases)
    }

    @Test
    fun secretsFailureLeavesAliasAlone() = runBlocking {
        val root = folder.root
        write(root, "secrets/${LocalData.API_KEY_FILE}", "ciphertext")
        val secrets = File(root, "secrets")
        assertTrue(secrets.setWritable(false, false))
        val keystore = FakeKeystore()

        try {
            assertFalse(eraser(root, keystore).eraseAll())

            assertTrue(keystore.aliases.isEmpty())
            assertTrue(secrets.exists())
        } finally {
            secrets.setWritable(true, false)
        }
    }

    @Test
    fun missingDirectoriesStillSucceed() = runBlocking {
        val root = folder.root
        write(root, "other.txt", "keep")

        assertTrue(eraser(root, FakeKeystore()).eraseAll())

        assertEquals("keep", File(root, "other.txt").readText())
        assertFalse(File(root, "logs").exists())
    }

    private fun eraser(root: File, keystore: FakeKeystore): LocalDataEraser {
        val clock = Clock.fixed(Instant.parse("2026-12-02T11:30:00Z"), ZoneOffset.ofHours(8))
        val log = OperationLog(File(root, "logs/ops.jsonl"), clock, Dispatchers.Unconfined)
        return LocalDataEraser(
            filesDir = root,
            operationLog = log,
            keystore = keystore,
            alias = LocalData.KEYSTORE_ALIAS,
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    private fun write(root: File, path: String, text: String) {
        val file = File(root, path)
        file.parentFile?.mkdirs()
        file.writeText(text)
    }

    private class FakeKeystore(
        private val result: Boolean = true,
        private val failure: Exception? = null,
        private val onErase: () -> Unit = {},
    ) : KeystoreAliasEraser {
        val aliases = mutableListOf<String>()

        override fun erase(alias: String): Boolean {
            onErase()
            aliases += alias
            failure?.let { throw it }
            return result
        }
    }
}
