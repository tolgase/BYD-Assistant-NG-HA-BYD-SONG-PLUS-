package com.bydassistantng.wake

import java.text.Normalizer
import java.util.Locale

/**
 * Song PLUS 1.8.0: the word that starts the assistant, as the driver typed it and as the detector needs it.
 *
 * The detector's acoustic model spells in upper-case English letters, so a word is kept as A-Z, apostrophes and spaces:
 * accents are dropped ("Léa" -> "LEA") and a word in another script is refused rather than guessed at. Several spellings
 * of the same name can be given, separated by commas ("Sofia, Sophia"): any of them starts the assistant, which is how a
 * name said differently by an Arabic, a French and an English speaker is covered.
 */
object WakePhrases {
    /** What is listened for until the driver chooses a word of their own. */
    const val DEFAULT = "Victoria"

    const val MAX_PHRASES = 4
    const val MIN_LETTERS = 4
    const val MAX_LETTERS = 24
    const val MAX_WORDS = 3

    enum class Problem { EMPTY, NOT_LATIN, TOO_SHORT, TOO_LONG, TOO_MANY }

    sealed interface Parsed {
        data class Ok(val phrases: List<String>) : Parsed
        data class Invalid(val problem: Problem) : Parsed
    }

    private val MARKS = Regex("\\p{M}+")
    private val NOT_KEPT = Regex("[^A-Z' ]")
    private val SPACES = Regex("\\s+")

    /** One spelling in the detector's alphabet, or null when it has letters of another script (Arabic, Cyrillic...). */
    fun normalize(raw: String): String? {
        val plain = Normalizer.normalize(raw.trim(), Normalizer.Form.NFD).replace(MARKS, "")
        val upper = plain.uppercase(Locale.ROOT).replace('’', '\'').replace('-', ' ')
        if (upper.any { it.isLetter() && it !in 'A'..'Z' }) return null
        return upper.replace(NOT_KEPT, " ").replace(SPACES, " ").trim().trim('\'').trim()
    }

    /** The spellings in [text] (comma separated), or why it cannot be used. */
    fun parse(text: String): Parsed {
        val parts = text.split(',', ';', '،', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return Parsed.Invalid(Problem.EMPTY)
        val phrases = LinkedHashSet<String>()
        for (part in parts) {
            val phrase = normalize(part) ?: return Parsed.Invalid(Problem.NOT_LATIN)
            val letters = phrase.count { it in 'A'..'Z' }
            if (letters == 0) return Parsed.Invalid(Problem.EMPTY)
            if (letters < MIN_LETTERS) return Parsed.Invalid(Problem.TOO_SHORT)
            if (letters > MAX_LETTERS || phrase.split(' ').size > MAX_WORDS) return Parsed.Invalid(Problem.TOO_LONG)
            phrases += phrase
        }
        if (phrases.size > MAX_PHRASES) return Parsed.Invalid(Problem.TOO_MANY)
        return Parsed.Ok(phrases.toList())
    }

    /** What is listened for: the driver's word when it can be used, otherwise the default. Never empty. */
    fun effective(text: String): List<String> =
        (parse(text) as? Parsed.Ok)?.phrases ?: (parse(DEFAULT) as Parsed.Ok).phrases

    /** "HEY SOFIA" as it is shown: "Hey Sofia". */
    fun display(phrase: String): String =
        phrase.lowercase(Locale.ROOT).split(' ').joinToString(" ") { word -> word.replaceFirstChar { it.titlecase(Locale.ROOT) } }
}

/** The three settings of the wake word. [text] blank means "the default word". */
data class WakeWordSettings(val enabled: Boolean = false, val text: String = "", val sensitivity: Int = WakeSensitivity.DEFAULT) {
    val phrases: List<String> get() = WakePhrases.effective(text)

    /** What the settings show in the word's field. */
    val shownText: String get() = text.ifBlank { WakePhrases.DEFAULT }
}

/**
 * How easily the word is taken as said, in five steps around 0 (shown like the conversation's own sensitivity: -2..+2).
 * A higher step needs less evidence: it hears a quiet or accented voice more often, and mistakes other speech for the
 * word more often. The numbers were chosen from the off-car measurements written up in docs/wake-word.md.
 */
object WakeSensitivity {
    const val MIN = -2
    const val MAX = 2
    const val DEFAULT = 0
    val RANGE = MIN..MAX

    fun clamp(step: Int): Int = step.coerceIn(MIN, MAX)

    /** The probability the detector must reach before it reports the word (lower = keener). */
    fun threshold(step: Int): Float = THRESHOLDS[clamp(step) - MIN]

    /** The bonus each matched piece of the word gets while it is being followed (higher = keener). */
    fun boost(step: Int): Float = BOOSTS[clamp(step) - MIN]

    private val THRESHOLDS = floatArrayOf(0.35f, 0.25f, 0.20f, 0.15f, 0.10f)
    private val BOOSTS = floatArrayOf(1.0f, 1.5f, 2.0f, 2.5f, 3.0f)
}
