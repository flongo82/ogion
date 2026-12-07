package io.github.flongo82.ogion.wakeword

import io.github.flongo82.ogion.agents.Agent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordsTest {

    @Test
    fun `each phrase calls its agent if it ends the phrase`() {
        for ((phrase, agent) in WakeWords.phrases) {
            assertEquals(phrase, agent, WakeWords.match(phrase))
            assertEquals(phrase, agent, WakeWords.match("[unk] $phrase"))
            assertEquals(phrase, agent, WakeWords.match("  $phrase  "))
        }
    }

    @Test
    fun `the name followed by other speech calls no one`() {
        for ((phrase, _) in WakeWords.phrases) {
            assertNull(phrase, WakeWords.match("$phrase [unk]"))
            assertNull(phrase, WakeWords.match("[unk] $phrase sette quattro"))
        }
    }

    @Test
    fun `both agents have at least one phrase`() {
        assertEquals(Agent.entries.toSet(), WakeWords.phrases.map { it.second }.toSet())
    }

    @Test
    fun `silence and any speech call no one`() {
        assertNull(WakeWords.match(""))
        assertNull(WakeWords.match("[unk]"))
        assertNull(WakeWords.match("[unk] [unk] [unk]"))
    }

    @Test
    fun `only whole words count, in the right order`() {
        assertNull(WakeWords.match("bartimeox"))
        assertNull(WakeWords.match("seized"))
        assertNull(WakeWords.match("sei zedd"))
        assertNull(WakeWords.match("zed sei"))
        assertNull(WakeWords.match("sei [unk] zed"))
        assertNull(WakeWords.match("bartimeo sx"))
        assertEquals(Agent.SAZED, WakeWords.match("ehi sei zed"))
        assertEquals(Agent.BARTIMAEUS, WakeWords.match("bartimeo s"))
    }

    @Test
    fun `the grammar contains phrases, decoys and the wildcard for the rest`() {
        val grammar = WakeWords.grammarJson(listOf("casa", "più", "casa"))
        assertTrue(grammar, grammar.startsWith("[") && grammar.endsWith("]"))
        assertTrue(grammar, grammar.endsWith(",\"[unk]\"]"))
        WakeWords.phrases.forEach { (phrase, _) -> assertTrue(grammar, grammar.contains("\"$phrase\"")) }
        assertEquals(grammar, 1, Regex("\"casa\"").findAll(grammar).count())
        // Accented letters stay as they are: Vosk does not decode Unicode escape sequences.
        assertTrue(grammar, grammar.contains("\"più\""))
    }

    @Test
    fun `a decoy equal to a key phrase is not repeated`() {
        val phrase = WakeWords.phrases.first().first
        val grammar = WakeWords.grammarJson(listOf(phrase))
        assertEquals(grammar, 1, Regex("\"$phrase\"").findAll(grammar).count())
    }

    @Test
    fun `the decoys in the assets are simple words without key phrases`() {
        val file = java.io.File("src/main/assets/wakeword/decoys.txt")
        val decoys = file.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        assertTrue("too few decoys: ${decoys.size}", decoys.size > 100)
        val keys = WakeWords.phrases.map { it.first }.toSet()
        decoys.forEach { word ->
            assertTrue(word, word !in keys && word.none { it == '"' || it == '\\' || it.isWhitespace() })
        }
    }
}
