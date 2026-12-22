package com.f300.aiptt

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression tests for the production lexicon tokenizer: multi-word numbers must be spoken as
 * number words (not spelled letter-by-letter), and frequent lexicon gaps ("or") must not fall
 * back to letter names ("oh-ar").
 */
class PiperEnglishTokenizerTest {
    private val tokenizer: PiperEnglishTokenizer by lazy {
        val dir = listOf(
            File("src/main/assets/models/tts-piper-en"),
            File("app/src/main/assets/models/tts-piper-en"),
            File("../app/src/main/assets/models/tts-piper-en"),
        ).firstOrNull { it.isDirectory } ?: error("Piper English assets not found from ${File(".").absolutePath}")
        val vocabulary = File(dir, "tokens.txt").readLines(Charsets.UTF_8)
            .filter { it.isNotEmpty() }
            .map { it.substring(0, it.lastIndexOf(' ')) }
            .toSet()
        val lexicon = HashMap<String, String>(180_000)
        File(dir, "english_lexicon.tsv").forEachLine(Charsets.UTF_8) { line ->
            val separator = line.indexOf('\t')
            if (separator > 0 && separator < line.lastIndex) {
                lexicon[line.substring(0, separator)] = line.substring(separator + 1)
            }
        }
        PiperEnglishTokenizer(vocabulary, lexicon)
    }

    @Test
    fun multiWordNumbersAreSpokenAsWordsNotSpelledLetters() {
        val tokens = tokenizer.tokenize("The report covers 2026 and 45 percent of the total budget.")
        val joined = tokens.joinToString("")
        assertTrue("2026 must be spoken as two thousand twenty six, got: $joined", joined.contains("tˈuː θˈaʊzənd twˈɛnti sˈɪks"))
        assertTrue("45 must be spoken as forty five, got: $joined", joined.contains("fˈɔːɹɾi fˈaɪv"))
        assertFalse("must not spell T-W-O letter by letter: $joined", joined.contains("ˈtiːdˈʌbəlj"))
        assertTrue("token count should stay near normal speech, was ${tokens.size}", tokens.size < 110)
    }

    @Test
    fun phoneNumbersAndTimesUseWholeNumberWords() {
        val tokens = tokenizer.tokenize("Please call 2435 3190 between 8:30 and 5:45 or send an email.")
        val joined = tokens.joinToString("")
        assertTrue("2435 must be two thousand four hundred thirty five, got: $joined", joined.contains("tˈuː θˈaʊzənd fˈoːɹ hˈʌndɹɪd θˈɜːɾi fˈaɪv"))
        assertTrue("3190 must be three thousand one hundred ninety, got: $joined", joined.contains("θɹˈiː θˈaʊzənd wˌʌn hˈʌndɹɪd"))
        assertTrue("5:45 must end in forty five, got: $joined", joined.contains("fˈɔːɹɾi fˈaɪv"))
        assertTrue("token count should stay near normal speech, was ${tokens.size}", tokens.size < 200)
    }

    @Test
    fun shortNumbersInWorkReportStayShort() {
        val tokens = tokenizer.tokenize("QA passing 38 of 46 cases.")
        val joined = tokens.joinToString("")
        assertTrue("38 must be thirty eight, got: $joined", joined.contains("θˈɜːɾi ˈeɪt"))
        assertTrue("46 must be forty six, got: $joined", joined.contains("fˈɔːɹɾi sˈɪks"))
        assertTrue("should be far shorter than the earlier 101-token spelling: ${tokens.size}", tokens.size < 80)
    }

    @Test
    fun missingCommonWordOrUsesPronunciationNotLetterNames() {
        val tokens = tokenizer.tokenize("Would you like tea or coffee, or water?")
        val joined = tokens.joinToString("")
        assertTrue("or must use its pronunciation: $joined", joined.contains("ˈɔːɹ"))
        assertFalse("or must not be spelled O-R ('oh-ar'): $joined", joined.contains("ˈoʊˈɑːɹ"))
    }

    @Test
    fun smartApostrophesInsideWordsStillUseLexiconEntries() {
        val tokens = tokenizer.tokenize("I don’t think it’s ready.")
        val joined = tokens.joinToString("")
        assertTrue("don’t must use the don't lexicon entry: $joined", joined.contains("dˈoʊnt"))
        assertTrue("it’s must use the it's lexicon entry: $joined", joined.contains("ɪts"))
    }
}
