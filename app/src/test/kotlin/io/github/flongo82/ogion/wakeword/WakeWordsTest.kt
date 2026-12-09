package io.github.flongo82.ogion.wakeword

import io.github.flongo82.ogion.agents.Agent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordsTest {

    /** Words one after another, 0.3 s each, starting from second 1. */
    private fun words(text: String): List<HeardWord> =
        text.split(" ").filter { it.isNotEmpty() }.mapIndexed { i, w -> HeardWord(w, 1.0 + 0.3 * i, 1.0 + 0.3 * (i + 1)) }

    private fun call(text: String, final: Boolean, now: Double = 10.0) = WakeWords.interpret(words(text), final, now)

    @Test
    fun `name and then silence is a call with a pause`() {
        for (phrase in WakeWords.phrases) {
            assertEquals(phrase.text, WakeCall(phrase.agent, CallPath.PAUSE, 1.0, 1.0 + 0.3 * phrase.words.size), call(phrase.text, final = true))
            val after = call("ehi ${phrase.text}", final = true)
            assertEquals(phrase.text, phrase.agent, after?.agent)
            assertEquals(phrase.text, 1.3, after!!.nameStart, 1e-9)
        }
    }

    @Test
    fun `name followed by other words is a continuous call`() {
        val sazed = call("sei zed ricordami il pane", final = false)
        assertEquals(WakeCall(Agent.SAZED, CallPath.CONTINUOUS, 1.0, 1.6), sazed)
        assertEquals(CallPath.CONTINUOUS, call("bartimeo s accendi la luce", final = true)?.path)
        assertEquals(Agent.BARTIMAEUS, call("bartimeo accendi", final = false)?.agent)
    }

    @Test
    fun `with the name last and no final result it waits, then it is continuous`() {
        // The name ends at second 1.6: for a while the final result could still arrive.
        assertNull(call("sei zed", final = false, now = 1.6 + WakeWords.CONTINUOUS_AFTER_S - 0.1))
        assertEquals(CallPath.CONTINUOUS, call("sei zed", final = false, now = 1.6 + WakeWords.CONTINUOUS_AFTER_S + 0.1)?.path)
    }

    @Test
    fun `said counts only with a pause`() {
        assertEquals(Agent.SAZED, call("said", final = true)?.agent)
        assertNull(call("said tre la mese", final = false))
        assertNull(call("said tre la mese", final = true))
        assertNull(call("said", final = false, now = 100.0))
    }

    @Test
    fun `both agents have a phrase that also counts in a continuous call`() {
        assertEquals(Agent.entries.toSet(), WakeWords.phrases.filterNot { it.pauseOnly }.map { it.agent }.toSet())
    }

    @Test
    fun `silence and any speech call no one`() {
        assertNull(call("", final = true))
        assertNull(call("[unk]", final = true))
        assertNull(call("casa sede bar timeo", final = true))
        assertNull(call("casa sede bar timeo", final = false))
    }

    @Test
    fun `only whole words count, in the right order`() {
        for (final in listOf(true, false)) {
            assertNull(call("bartimeox", final))
            assertNull(call("seized", final))
            assertNull(call("sei zedd", final))
            assertNull(call("zed sei", final))
            assertNull(call("sei [unk] zed", final))
        }
    }

    @Test
    fun `Sazed counts only if the full model hears it as said, size or zed`() {
        assertTrue(WakeWords.needsConfirmation(Agent.SAZED))
        assertTrue(WakeWords.confirmed(Agent.SAZED, "said"))
        assertTrue(WakeWords.confirmed(Agent.SAZED, "size"))
        assertTrue(WakeWords.confirmed(Agent.SAZED, "sai zed che mi"))
        assertTrue(WakeWords.confirmed(Agent.SAZED, "said il libro"))
        // The false alarms of 2026-12-07: the TV and a trap phrase.
        assertFalse(WakeWords.confirmed(Agent.SAZED, "stai utilizzando lo stesso"))
        assertFalse(WakeWords.confirmed(Agent.SAZED, "sei"))
        assertFalse(WakeWords.confirmed(Agent.SAZED, "sei zero sette"))
        assertFalse(WakeWords.confirmed(Agent.SAZED, ""))
        assertFalse(WakeWords.confirmed(Agent.SAZED, "saidè"))
    }

    @Test
    fun `Sazed after a silence counts even if the full model only hears sei`() {
        assertTrue(WakeWords.confirmed(Agent.SAZED, "sei", silenceBefore = true))
        assertTrue(WakeWords.confirmed(Agent.SAZED, "sei zero", silenceBefore = true))
        assertTrue(WakeWords.confirmed(Agent.SAZED, "said", silenceBefore = true))
        assertFalse(WakeWords.confirmed(Agent.SAZED, "", silenceBefore = true))
        assertFalse(WakeWords.confirmed(Agent.SAZED, "inizia da zero", silenceBefore = true))
        assertFalse(WakeWords.confirmed(Agent.SAZED, "sei", silenceBefore = false))
    }

    @Test
    fun `Bartimaeus counts if the full model hears it as in the real calls`() {
        assertTrue(WakeWords.needsConfirmation(Agent.BARTIMAEUS))
        // The real calls of 2026-12-08.
        for (heard in listOf("bartimeo", "bartimeo us", "basti news", "balti mans", "dal times", "martin", "mar tmnews", "basti meu", "marti myers")) {
            assertTrue(heard, WakeWords.confirmed(Agent.BARTIMAEUS, heard))
            assertTrue(heard, WakeWords.confirmed(Agent.BARTIMAEUS, heard, silenceBefore = true))
        }
        // The false alarms of 2026-12-08 and 2026-12-09.
        for (heard in listOf("", "sinistra", "divertimento", "privati vostra", "cercando un particolare", "il festival artemis qua")) {
            assertFalse(heard, WakeWords.confirmed(Agent.BARTIMAEUS, heard))
            assertFalse(heard, WakeWords.confirmed(Agent.BARTIMAEUS, heard, silenceBefore = true))
        }
    }

    @Test
    fun `the grammar contains phrases, decoys and the wildcard for the rest`() {
        val grammar = WakeWords.grammarJson(listOf("casa", "più", "casa"))
        assertTrue(grammar, grammar.startsWith("[") && grammar.endsWith(",\"[unk]\"]"))
        WakeWords.phrases.forEach { assertTrue(grammar, grammar.contains("\"${it.text}\"")) }
        assertEquals(grammar, 1, Regex("\"casa\"").findAll(grammar).count())
        // Accented letters stay as they are: Vosk does not decode Unicode escape sequences.
        assertTrue(grammar, grammar.contains("\"più\""))
    }

    @Test
    fun `a decoy equal to a key phrase is not repeated`() {
        val phrase = WakeWords.phrases.first().text
        val grammar = WakeWords.grammarJson(listOf(phrase))
        assertEquals(grammar, 1, Regex("\"$phrase\"").findAll(grammar).count())
    }

    @Test
    fun `the decoys in the assets are simple words without key phrases`() {
        val file = java.io.File("src/main/assets/wakeword/decoys.txt")
        val decoys = file.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        assertTrue("too few decoys: ${decoys.size}", decoys.size > 100)
        val keys = WakeWords.phrases.map { it.text }.toSet()
        decoys.forEach { word ->
            assertTrue(word, word !in keys && word.none { it == '"' || it == '\\' || it.isWhitespace() })
        }
    }
}
