package com.autodroid.assistant.skill

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VerifiedPhrasesTest {

    private val filesDir: File = Files.createTempDirectory("verified-phrases-test").toFile()

    private fun newStore() = VerifiedPhrases(filesDir, Dispatchers.Unconfined)

    private fun file() = File(filesDir, "skills/verified_phrases.json")

    private fun writeFile(text: String) {
        file().parentFile?.mkdirs()
        file().writeText(text)
    }

    @After
    fun cleanUp() {
        filesDir.deleteRecursively()
    }

    @Test
    fun missingFileIsEmpty() = runBlocking {
        assertEquals(emptyList<PhraseEntry>(), newStore().load())
        assertFalse(file().exists())
    }

    @Test
    fun emptyFileIsEmpty() = runBlocking {
        writeFile("")
        assertEquals(emptyList<PhraseEntry>(), newStore().load())
    }

    @Test
    fun validFileIsRead() = runBlocking {
        writeFile("""{"phrases":[{"phrase":"打开 WLAN","procedure":"OpenWlan"}]}""")

        assertEquals(listOf(PhraseEntry("打开 WLAN", "OpenWlan")), newStore().load())
    }

    @Test
    fun extraFieldsAreIgnored() = runBlocking {
        writeFile("""{"phrases":[{"phrase":"打开 WLAN","procedure":"OpenWlan","note":"x"}]}""")

        assertEquals(listOf(PhraseEntry("打开 WLAN", "OpenWlan")), newStore().load())
    }

    @Test
    fun corruptFileIsEmptyAndIsNotOverwritten() = runBlocking {
        writeFile("not json")
        val store = newStore()

        assertEquals(emptyList<PhraseEntry>(), store.load())
        assertFalse(store.save(PhraseEntry("打开 WLAN", "OpenWlan")))
        assertEquals("not json", file().readText())
    }

    @Test
    fun missingFieldIsTreatedAsCorrupt() = runBlocking {
        writeFile("""{"phrases":[{"phrase":"打开 WLAN"}]}""")
        val store = newStore()

        assertEquals(emptyList<PhraseEntry>(), store.load())
        assertFalse(store.save(PhraseEntry("打开 WLAN", "OpenWlan")))
        assertTrue(file().readText().contains("打开 WLAN"))
        assertFalse(file().readText().contains("OpenWlan"))
    }

    @Test
    fun wrongTypeIsTreatedAsCorrupt() = runBlocking {
        writeFile("""{"phrases":[{"phrase":1,"procedure":"OpenWlan"}]}""")

        assertEquals(emptyList<PhraseEntry>(), newStore().load())
    }

    @Test
    fun phrasesNotArrayIsCorrupt() = runBlocking {
        writeFile("""{"phrases":"x"}""")

        assertEquals(emptyList<PhraseEntry>(), newStore().load())
    }

    @Test
    fun saveCreatesObjectFileAndNoTemporaryFile() = runBlocking {
        val store = newStore()

        assertTrue(store.save(PhraseEntry("打开 WLAN", "OpenWlan")))

        val json = JSONObject(file().readText())
        assertTrue(json.has("phrases"))
        val phrases = json.getJSONArray("phrases")
        assertEquals(1, phrases.length())
        assertEquals("打开 WLAN", phrases.getJSONObject(0).getString("phrase"))
        assertEquals("OpenWlan", phrases.getJSONObject(0).getString("procedure"))
        assertFalse(File(file().parentFile, "${file().name}.tmp").exists())
    }

    @Test
    fun saveDeduplicatesByPhrase() = runBlocking {
        val store = newStore()
        store.save(PhraseEntry("打开 WLAN", "OpenWlan"))
        store.save(PhraseEntry("打开 WLAN", "OpenWlan"))

        assertEquals(listOf(PhraseEntry("打开 WLAN", "OpenWlan")), store.load())
    }

    @Test
    fun saveKeepsOtherEntries() = runBlocking {
        writeFile(
            """{"phrases":[{"phrase":"把亮度调到 {n}","procedure":"SetBrightness"},{"phrase":"未知","procedure":"Unknown"}]}""",
        )
        val store = newStore()

        assertTrue(store.save(PhraseEntry("打开 WLAN", "OpenWlan")))

        val entries = store.load()
        assertEquals(3, entries.size)
        assertEquals(PhraseEntry("把亮度调到 {n}", "SetBrightness"), entries[0])
        assertEquals(PhraseEntry("未知", "Unknown"), entries[1])
        assertEquals(PhraseEntry("打开 WLAN", "OpenWlan"), entries[2])
    }

    @Test
    fun slotPhraseIsLoadedButNotMatched() = runBlocking {
        writeFile("""{"phrases":[{"phrase":"把亮度调到 {n}","procedure":"SetBrightness"}]}""")

        val entries = newStore().load()
        assertEquals(1, entries.size)
        assertNull(matchPhrase(entries, "把亮度调到 40"))
    }

    @Test
    fun matchIsExactWholeSentence() {
        val entries = listOf(PhraseEntry("打开 WLAN", "OpenWlan"))

        assertEquals(entries[0], matchPhrase(entries, "打开 WLAN"))
        assertNull(matchPhrase(entries, "请打开 WLAN"))
        assertNull(matchPhrase(entries, " 打开 WLAN"))
    }

    @Test
    fun duplicatePhraseReturnsFirstEntry() {
        val entries = listOf(
            PhraseEntry("打开 WLAN", "OpenWlan"),
            PhraseEntry("打开 WLAN", "Other"),
        )

        assertEquals(PhraseEntry("打开 WLAN", "OpenWlan"), matchPhrase(entries, "打开 WLAN"))
    }
}
