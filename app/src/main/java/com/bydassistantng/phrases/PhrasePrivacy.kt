package com.bydassistantng.phrases

import com.bydassistantng.greeting.LineLanguage
import java.text.Normalizer

/**
 * Song PLUS 1.7.11: what may be kept in the offline phrase cache, and how a spoken reply is matched to a phrase. Pure.
 *
 * The rule is narrow on purpose: only a phrase of [PhraseCatalog] is ever kept, and only when its words carry nothing
 * personal — no digit (a phone number, a plate, a house number, a time), no e-mail or web address, nothing that reads like
 * a street or an address, nothing long. What the driver said and what the model said in a conversation are never kept;
 * a reply is only stored when, as a whole, it is one of the catalog's phrases word for word.
 */
object PhrasePrivacy {
    /** The longest phrase that is kept; anything longer is a sentence about something, not a reusable phrase. */
    const val MAX_CHARS = 90

    private val DIGITS = Regex("[0-9٠-٩۰-۹]")
    private val ADDRESS_WORDS = Regex(
        "(?i)\\b(street|road|avenue|boulevard|blvd|rue|route de|chemin|impasse|zip|postcode|code postal|apt|apartment|suite)\\b|شارع|نهج|طريق رقم|زنقة",
    )

    /** Whether [text] carries nothing that could be personal. */
    fun isSafe(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty() || t.length > MAX_CHARS) return false
        if (DIGITS.containsMatchIn(t)) return false
        if (t.contains('@') || t.contains("http", ignoreCase = true) || t.contains("www.", ignoreCase = true)) return false
        if (ADDRESS_WORDS.containsMatchIn(t)) return false
        return true
    }

    /** The phrase of the catalog [spoken] is, word for word (ignoring case, accents, punctuation and spacing), in [language]; or null. */
    fun matchCatalog(spoken: String, language: LineLanguage): Phrase? {
        if (!isSafe(spoken)) return null
        val key = normalize(spoken)
        if (key.isEmpty()) return null
        return PhraseCatalog.ALL.firstOrNull { normalize(it.text(language)) == key && isSafe(it.text(language)) }
    }

    /** The catalog phrase [spoken] is, in whichever language it matches; null when none. */
    fun matchAnyLanguage(spoken: String): Pair<Phrase, LineLanguage>? {
        for (language in LineLanguage.entries) {
            matchCatalog(spoken, language)?.let { return it to language }
        }
        return null
    }

    /**
     * How close a transcript of what was spoken is to the text it was meant to be: the share of the text's words that were
     * heard, 0..1. Used to throw away a recording in which the model said something else.
     */
    fun closeness(expected: String, heard: String): Double {
        val want = normalize(expected).split(' ').filter { it.isNotEmpty() }
        if (want.isEmpty()) return 0.0
        val got = normalize(heard).split(' ').filter { it.isNotEmpty() }.toMutableList()
        var found = 0
        for (w in want) {
            val i = got.indexOf(w)
            if (i >= 0) {
                found++
                got.removeAt(i)
            }
        }
        // Extra words the model added count against it too.
        val extra = got.size
        return (found.toDouble() / want.size) * (want.size.toDouble() / (want.size + extra))
    }

    fun normalize(text: String): String {
        val decomposed = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
        val noMarks = decomposed.replace(Regex("\\p{Mn}+"), "") // accents, and the Arabic short vowels and shadda
        return noMarks.replace('’', '\'').replace(Regex("[^\\p{L}\\p{N}']+"), " ").trim().replace(Regex("\\s+"), " ")
    }
}
