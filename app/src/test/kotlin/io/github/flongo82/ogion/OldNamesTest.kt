package io.github.flongo82.ogion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class OldNamesTest {
    @get:Rule val temp = TemporaryFolder()

    private fun file(dir: File, path: String, text: String = path) =
        File(dir, path).apply { parentFile.mkdirs(); writeText(text) }

    private fun tree(dir: File): List<String> =
        dir.walkTopDown().filter { it.isFile }.map { it.relativeTo(dir).path }.sorted().toList()

    @Test
    fun `the italian files and folders move to the english names`() {
        val dir = temp.root
        file(dir, "chiamate/20261211-090431-BARTIMAEUS-CONTINUOUS.wav")
        file(dir, "chiamate/20261211-090433-BARTIMAEUS-MANDATO.wav")
        file(dir, "chiamate/20261211-090500-SAZED-PAUSE-SCARTATA.wav")
        file(dir, "diario.txt", "today")
        file(dir, "diario.1.txt", "before")
        file(dir, "prove/conferma-no.wav")
        file(dir, "vocali/sazed-20261211-0900-4000ms.ogg")
        file(dir, "vocali/sazed-20261211-0900-4000ms.ogg.inviato")
        file(dir, "vocali/sazed-20261211-0910-3000ms.ogg")
        file(dir, "telegram/db.sqlite")

        OldNames.moveFiles(dir)

        assertEquals(
            listOf(
                "calls/20261211-090431-BARTIMAEUS-CONTINUOUS.wav",
                "calls/20261211-090433-BARTIMAEUS-SENT.wav",
                "calls/20261211-090500-SAZED-PAUSE-REJECTED.wav",
                "diary.1.txt",
                "diary.txt",
                "telegram/db.sqlite",
                "test-audio/conferma-no.wav",
                "voice-notes/sazed-20261211-0900-4000ms.ogg",
                "voice-notes/sazed-20261211-0900-4000ms.ogg.sent",
                "voice-notes/sazed-20261211-0910-3000ms.ogg",
            ),
            tree(dir),
        )
        assertEquals("today", File(dir, "diary.txt").readText())
        assertEquals("before", File(dir, "diary.1.txt").readText())
    }

    @Test
    fun `running it again changes nothing`() {
        val dir = temp.root
        file(dir, "vocali/a.ogg")
        file(dir, "diario.txt")
        OldNames.moveFiles(dir)
        val once = tree(dir)
        assertEquals(emptyList<String>(), OldNames.moveFiles(dir))
        assertEquals(once, tree(dir))
    }

    @Test
    fun `if the new folder already exists the old files join it without overwriting`() {
        val dir = temp.root
        file(dir, "vocali/a.ogg", "old a")
        file(dir, "vocali/b.ogg", "old b")
        file(dir, "voice-notes/a.ogg", "new a")
        file(dir, "diario.txt", "old diary")
        file(dir, "diary.txt", "new diary")

        OldNames.moveFiles(dir)

        assertEquals("new a", File(dir, "voice-notes/a.ogg").readText())
        assertEquals("old b", File(dir, "voice-notes/b.ogg").readText())
        assertEquals("new diary", File(dir, "diary.txt").readText())
        assertTrue(File(dir, "vocali/a.ogg").exists())
        assertFalse(File(dir, "vocali/b.ogg").exists())
    }

    @Test
    fun `settings move to the new keys, the telegram database key above all`() {
        val existing = mapOf("chiave_database" to "ZW5jcnlwdGVk", "invio_da" to 1765400000000L, "api_id" to 123)
        val moves = OldNames.keyMoves(existing, OldNames.KEYS.getValue("telegram"))
        assertEquals(
            listOf(
                Triple("chiave_database", "database_key", "ZW5jcnlwdGVk"),
                Triple("invio_da", "send_from", 1765400000000L),
            ),
            moves,
        )
        assertEquals(
            listOf(Triple("ascolto_voluto", "listening_wanted", true)),
            OldNames.keyMoves(mapOf("ascolto_voluto" to true), OldNames.KEYS.getValue("ogion")),
        )
    }

    @Test
    fun `a key already set under the new name is not overwritten`() {
        val existing = mapOf("chiave_database" to "old", "database_key" to "new")
        assertEquals(emptyList<Triple<String, String, Any>>(), OldNames.keyMoves(existing, OldNames.KEYS.getValue("telegram")))
    }
}
