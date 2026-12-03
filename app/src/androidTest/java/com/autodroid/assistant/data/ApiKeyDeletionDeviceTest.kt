package com.autodroid.assistant.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.autodroid.assistant.log.OperationLog
import java.io.File
import java.security.KeyStore
import java.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/**
 * 删除本机数据覆盖密钥文件和别名。用临时根目录、临时日志和测试别名，
 * 不碰生产 filesDir、生产删除器或生产别名。
 */
@RunWith(AndroidJUnit4::class)
class ApiKeyDeletionDeviceTest {

    @Rule
    @JvmField
    val folder = TemporaryFolder()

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
    fun eraseAllRemovesKeyFileAndTestAlias() = runBlocking {
        val root = folder.root
        val store = ApiKeyStore(
            root,
            AndroidKeystoreKeyProtector(TEST_ALIAS),
            Dispatchers.IO,
        )
        assertTrue(store.save("sk-test-deletion"))
        write(root, "skills/${LocalData.VERIFIED_PHRASES_FILE}", "{}")
        write(root, "a11y/${LocalData.CONFIRMATION_FILE}", "{}")
        write(root, "logs/${LocalData.OPS_LOG_FILE}", "line\n")
        write(root, "other.txt", "keep")

        val log = OperationLog(
            file = File(root, "logs/${LocalData.OPS_LOG_FILE}"),
            clock = Clock.systemDefaultZone(),
            ioDispatcher = Dispatchers.IO,
        )
        val eraser = LocalDataEraser(
            filesDir = root,
            operationLog = log,
            keystore = AndroidKeystoreAliasEraser(),
            alias = TEST_ALIAS,
            ioDispatcher = Dispatchers.IO,
        )

        assertTrue(eraser.eraseAll())

        assertFalse(File(root, LocalData.SECRETS_DIR).exists())
        assertFalse(File(root, LocalData.SKILLS_DIR).exists())
        assertFalse(File(root, LocalData.A11Y_DIR).exists())
        assertFalse(File(root, LocalData.LOGS_DIR).exists())
        assertFalse(containsAlias(TEST_ALIAS))
        assertEquals("keep", File(root, "other.txt").readText())
    }

    private fun write(root: File, path: String, text: String) {
        val file = File(root, path)
        file.parentFile?.mkdirs()
        file.writeText(text)
    }

    private fun containsAlias(alias: String): Boolean {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return keyStore.containsAlias(alias)
    }

    private companion object {
        const val TEST_ALIAS = "autodroid_api_key_test"
    }
}
