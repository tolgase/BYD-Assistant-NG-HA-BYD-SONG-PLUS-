package com.bydassistantng.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WakePhrasesTest {
    private fun ok(text: String) = (WakePhrases.parse(text) as WakePhrases.Parsed.Ok).phrases
    private fun problem(text: String) = (WakePhrases.parse(text) as WakePhrases.Parsed.Invalid).problem

    @Test
    fun aWordIsKeptInTheDetectorsAlphabet() {
        assertEquals("VICTORIA", WakePhrases.normalize("  Victoria "))
        assertEquals("HEY SOFIA", WakePhrases.normalize("hey   sofia!"))
        assertEquals("LEA", WakePhrases.normalize("Léa"))
        assertEquals("ZOE", WakePhrases.normalize("Zoë"))
        assertEquals("O'CLOCK", WakePhrases.normalize("o’clock"))
        assertEquals("ANNE MARIE", WakePhrases.normalize("Anne-Marie"))
        assertEquals("K", WakePhrases.normalize("K2000"))
    }

    @Test
    fun aWordInAnotherScriptIsRefusedNotGuessed() {
        assertNull(WakePhrases.normalize("ياسمين"))
        assertNull(WakePhrases.normalize("Виктория"))
        assertEquals(WakePhrases.Problem.NOT_LATIN, problem("ياسمين"))
        assertEquals(WakePhrases.Problem.NOT_LATIN, problem("Victoria, فيكتوريا"))
    }

    @Test
    fun severalSpellingsAreSeparatedByCommas() {
        assertEquals(listOf("SOFIA", "SOPHIA"), ok("Sofia, Sophia"))
        assertEquals(listOf("SOFIA", "SOPHIA"), ok("sofia;SOPHIA\n"))
        assertEquals(listOf("SOFIA", "SOPHIA"), ok("Sofia، Sophia"))
        // The same spelling twice is one spelling.
        assertEquals(listOf("SOFIA"), ok("Sofia, sofia , SOFIA"))
    }

    @Test
    fun whatCannotBeUsedSaysWhy() {
        assertEquals(WakePhrases.Problem.EMPTY, problem(""))
        assertEquals(WakePhrases.Problem.EMPTY, problem(" , , "))
        assertEquals(WakePhrases.Problem.EMPTY, problem("1234"))
        assertEquals(WakePhrases.Problem.TOO_SHORT, problem("Aya"))
        assertEquals(WakePhrases.Problem.TOO_SHORT, problem("Victoria, Bo"))
        assertEquals(WakePhrases.Problem.TOO_LONG, problem("a".repeat(25)))
        assertEquals(WakePhrases.Problem.TOO_LONG, problem("hey there my car"))
        assertEquals(WakePhrases.Problem.TOO_MANY, problem("Anna, Bella, Carla, Diana, Elena"))
        assertEquals(4, ok("Anna, Bella, Carla, Diana").size)
        assertEquals(listOf("A".repeat(24)), ok("a".repeat(24)))
    }

    @Test
    fun aBlankOrUnusableWordFallsBackToTheDefault() {
        val default = listOf(WakePhrases.DEFAULT.uppercase())
        assertEquals(default, WakePhrases.effective(""))
        assertEquals(default, WakePhrases.effective("ياسمين"))
        assertEquals(default, WakePhrases.effective("ab"))
        assertEquals(listOf("JARVIS"), WakePhrases.effective("Jarvis"))
        // The default itself must be a word the rules accept.
        assertTrue(WakePhrases.parse(WakePhrases.DEFAULT) is WakePhrases.Parsed.Ok)
    }

    @Test
    fun aPhraseIsShownWithCapitals() {
        assertEquals("Victoria", WakePhrases.display("VICTORIA"))
        assertEquals("Hey Sofia", WakePhrases.display("HEY SOFIA"))
    }

    @Test
    fun theWakeWordIsOffUntilSwitchedOn() {
        val fresh = WakeWordSettings()
        assertFalse(fresh.enabled)
        assertEquals(WakeSensitivity.DEFAULT, fresh.sensitivity)
        assertEquals(WakePhrases.DEFAULT, fresh.shownText)
        assertEquals(listOf(WakePhrases.DEFAULT.uppercase()), fresh.phrases)
        assertEquals("Nour el", WakeWordSettings(text = "Nour el").shownText)
    }

    @Test
    fun sensitivityGoesFromStrictToKeen() {
        assertEquals(0, WakeSensitivity.DEFAULT)
        assertEquals(WakeSensitivity.MIN, WakeSensitivity.clamp(-9))
        assertEquals(WakeSensitivity.MAX, WakeSensitivity.clamp(9))
        val steps = WakeSensitivity.RANGE.toList()
        assertEquals(5, steps.size)
        for ((lower, higher) in steps.zipWithNext()) {
            assertTrue("a higher step needs less evidence", WakeSensitivity.threshold(higher) < WakeSensitivity.threshold(lower))
            assertTrue("a higher step follows the word more eagerly", WakeSensitivity.boost(higher) > WakeSensitivity.boost(lower))
        }
        for (step in steps) {
            assertTrue(WakeSensitivity.threshold(step) > 0f && WakeSensitivity.threshold(step) < 1f)
            assertTrue(WakeSensitivity.boost(step) > 0f)
        }
        // Out of range is the nearest end, never a crash.
        assertEquals(WakeSensitivity.threshold(WakeSensitivity.MAX), WakeSensitivity.threshold(50), 0f)
    }
}

class WakeTokenizerTest {
    private val assets = File("src/main/assets/wakeword")
    private val tokenizer = WakeTokenizer(File(assets, "pieces.tsv").readLines(Charsets.UTF_8).asSequence())

    // What SentencePiece itself gives for the model's own file (bpe.model), written down when the model was packed.
    private val reference = mapOf(
        "VICTORIA" to "▁VI C T OR IA",
        "HEY SOFIA" to "▁HE Y ▁SO F IA",
        "SOPHIA" to "▁SO PH IA",
        "YASMINA" to "▁ Y AS M IN A",
        "HELLO WORLD" to "▁HE LL O ▁WORLD",
        "O'CLOCK" to "▁O ' C LO CK",
        "SAMIRA" to "▁SA M IR A",
        "JASMINE" to "▁JA S M IN E",
        "MERRY CHRISTMAS" to "▁ME R RY ▁ CH R IST MA S",
        "HAPPY NEW YEAR" to "▁HA PP Y ▁NEW ▁YEAR",
        "OLIVIA" to "▁O LI VI A",
        "SONG PLUS" to "▁SO NG ▁P LU S",
        "ZZZ" to "▁ Z Z Z",
        "XYLOPHONE" to "▁ X Y LO PH ONE",
        "A" to "▁A",
    )

    @Test
    fun wordsAreCutTheWayTheModelWasTrained() {
        assertTrue(tokenizer.isUsable)
        for ((phrase, pieces) in reference) {
            assertEquals(phrase, pieces, tokenizer.encode(phrase)?.joinToString(" "))
        }
    }

    @Test
    fun thePiecesAreTheModelsOwnInItsOrder() {
        val pieces = File(assets, "pieces.tsv").readLines(Charsets.UTF_8).filter { it.isNotBlank() }.map { it.substringBeforeLast('\t') }
        val tokens = File(assets, "tokens.txt").readLines(Charsets.UTF_8).filter { it.isNotBlank() }.map { it.substringBeforeLast(' ') }
        assertEquals(500, tokens.size)
        assertEquals(tokens, pieces)
    }

    @Test
    fun theModelFilesArePacked() {
        for (name in listOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt", "pieces.tsv")) {
            assertTrue("$name is missing or empty: run tools/fetch_wakeword.py", File(assets, name).length() > 0)
        }
    }

    @Test
    fun everyPieceOfAWordIsOneTheModelKnows() {
        val known = File(assets, "tokens.txt").readLines(Charsets.UTF_8).map { it.substringBeforeLast(' ') }.toSet()
        for (phrase in listOf("VICTORIA", "HEY SOFIA", "QUETZALCOATL", "MY CAR", "ABCDEFGHIJKLMNOPQRSTUVWXYZ")) {
            val pieces = tokenizer.encode(phrase)!!
            assertTrue(pieces.all { it in known })
            // Put back together, the pieces are the phrase, each word marked at its start.
            assertEquals(phrase.split(' ').joinToString("") { WakeTokenizer.WORD_START + it }, pieces.joinToString(""))
        }
    }

    @Test
    fun aLetterTheModelHasNoPieceForGivesNothing() {
        assertNull(tokenizer.encode("VICTORIA2"))
        assertNull(tokenizer.encode("ياسمين"))
        assertNull(tokenizer.encode(""))
        assertNull(tokenizer.keywordLine("ياسمين", 1.5f, 0.25f))
    }

    @Test
    fun theKeywordListCarriesTheBonusTheBarAndTheName() {
        assertEquals("▁VI C T OR IA :2.00 #0.20 @VICTORIA", tokenizer.keywordLine("VICTORIA", 2.0f, 0.2f))
        assertEquals("▁HE Y ▁SO F IA :1.50 #0.25 @HEY_SOFIA", tokenizer.keywordLine("HEY SOFIA", 1.5f, 0.25f))
        assertEquals("HEY SOFIA", WakeTokenizer.phraseOf("HEY_SOFIA"))
        val file = tokenizer.keywordsFile(listOf("SOFIA", "SOPHIA"), WakeSensitivity.DEFAULT)
        assertEquals(2, file.trim().lines().size)
        assertTrue(file.endsWith("\n"))
        val expected = String.format(java.util.Locale.ROOT, ":%.2f #%.2f", WakeSensitivity.boost(0), WakeSensitivity.threshold(0))
        assertTrue(file.lines().filter { it.isNotBlank() }.all { expected in it })
        // The default word can always be listened for.
        assertTrue(tokenizer.keywordsFile(WakePhrases.effective(""), WakeSensitivity.DEFAULT).isNotBlank())
    }

    @Test
    fun theNumbersAreWrittenWithADotInEveryLocale() {
        val before = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.FRANCE)
            assertEquals("▁VI C T OR IA :2.50 #0.15 @VICTORIA", tokenizer.keywordLine("VICTORIA", 2.5f, 0.15f))
        } finally {
            java.util.Locale.setDefault(before)
        }
    }
}
