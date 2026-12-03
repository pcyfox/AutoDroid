package com.autodroid.assistant.probe

import com.autodroid.assistant.data.LocalData
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class A11yConfirmationStoreTest {

    @Rule
    @JvmField
    val folder = TemporaryFolder()

    @Test
    fun missingFileIsUnconfirmedAndCreatesNothing() = runBlocking {
        val store = store()

        store.refresh()

        assertEquals(A11yConfirmationState.Unconfirmed, store.state.value)
        assertNull(store.confirmation.value)
        assertFalse(a11yDir().exists())
    }

    @Test
    fun saveAndRefreshKeepTheWholeRecord() = runBlocking {
        val store = store()
        val record = store.newConfirmation(true, true, true)

        assertTrue(store.save(record))

        assertEquals(CONFIRMED_AT, record.confirmedAt)
        assertTrue(confirmationFile().isFile)
        assertEquals(A11yConfirmationState.Confirmed, store.state.value)
        assertEquals(record, store.confirmation.value)

        val reloaded = store()
        reloaded.refresh()

        assertEquals(A11yConfirmationState.Confirmed, reloaded.state.value)
        assertEquals(record, reloaded.confirmation.value)
    }

    @Test
    fun buildMismatchIsUnconfirmedWithNullConfirmation() = runBlocking {
        writeConfirmation(
            A11yConfirmation(BUILD, true, true, true, CONFIRMED_AT),
        )
        val store = store(build = "CP3A.261005.000")

        store.refresh()

        assertEquals(A11yConfirmationState.Unconfirmed, store.state.value)
        assertNull(store.confirmation.value)
        assertTrue(confirmationFile().isFile)
    }

    @Test
    fun unreadableFileIsUnconfirmedWithNullConfirmation() = runBlocking {
        assertTrue(confirmationFile().mkdirs())
        val store = store()

        store.refresh()

        assertEquals(A11yConfirmationState.Unconfirmed, store.state.value)
        assertNull(store.confirmation.value)
        assertTrue(confirmationFile().isDirectory)
    }

    @Test
    fun saveOverwritesTheOldRecordAndTime() = runBlocking {
        val first = store(clock = clockAt(0))
        assertTrue(first.save(first.newConfirmation(true, true, true)))

        val second = store(clock = clockAt(5))
        val record = second.newConfirmation(false, true, true)
        assertTrue(second.save(record))

        val parsed = parseConfirmation(confirmationFile().readText())
        assertEquals(record, parsed)
        assertEquals("2026-12-03T10:05:00+08:00", parsed?.confirmedAt)
        assertEquals(A11yConfirmationState.Failed, second.state.value)
        assertFalse(parsed!!.coexistsWithScene)
    }

    @Test
    fun failedSaveKeepsTheOldFileAndState() = runBlocking {
        val store = store()
        val old = store.newConfirmation(true, true, true)
        assertTrue(store.save(old))
        // 临时路径被目录占住，写入失败；旧文件和两个流都不动。
        val tmp = File(a11yDir(), "confirmation.json.tmp")
        assertTrue(tmp.mkdirs())
        File(tmp, "keep").writeText("x")
        val before = confirmationFile().readText()

        val next = store.newConfirmation(false, false, false)
        assertFalse(store.save(next))

        assertEquals(before, confirmationFile().readText())
        assertEquals(A11yConfirmationState.Confirmed, store.state.value)
        assertEquals(old, store.confirmation.value)
        assertTrue(tmp.isDirectory)
    }

    @Test
    fun successfulSaveLeavesNoTemporaryFile() = runBlocking {
        val store = store()

        assertTrue(store.save(store.newConfirmation(true, true, true)))

        assertFalse(File(a11yDir(), "confirmation.json.tmp").exists())
        assertEquals(
            listOf(LocalData.CONFIRMATION_FILE),
            a11yDir().listFiles()?.map { it.name }?.sorted(),
        )
    }

    private fun store(
        build: String = BUILD,
        clock: Clock = clockAt(0),
    ): A11yConfirmationStore = A11yConfirmationStore(
        file = confirmationFile(),
        build = build,
        clock = clock,
        ioDispatcher = Dispatchers.Unconfined,
    )

    private fun a11yDir(): File = File(folder.root, LocalData.A11Y_DIR)

    private fun confirmationFile(): File = File(a11yDir(), LocalData.CONFIRMATION_FILE)

    private fun writeConfirmation(record: A11yConfirmation) {
        assertTrue(a11yDir().mkdirs())
        confirmationFile().writeText(encodeConfirmation(record))
    }

    private fun clockAt(minutes: Long): Clock = Clock.fixed(
        Instant.parse("2026-12-03T02:00:00.789Z").plusSeconds(minutes * 60),
        ZoneOffset.ofHours(8),
    )

    private companion object {
        const val BUILD = "CP3A.261005.005"
        const val CONFIRMED_AT = "2026-12-03T10:00:00+08:00"
    }
}
