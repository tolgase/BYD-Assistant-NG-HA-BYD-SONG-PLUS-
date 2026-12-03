package com.bydassistantng.phrases

/**
 * Song PLUS 1.7.12: what may be kept in the *dynamic* offline voice cache, and how a question asked offline is matched
 * to a cached answer. Pure, so it is unit-tested on its own.
 *
 * The dynamic cache keeps the real audio of ordinary, general answers the assistant gives ("the capital of France is
 * Paris", "water boils at a hundred degrees", "you're welcome"), so that the same question asked again without internet
 * is answered in the assistant's own voice instead of the head unit's flat speech engine. It must never keep anything
 * personal. The rule is deliberately strict — a missed cache only means the flat voice answers once more, while a kept
 * secret would be a real leak — so a clip is refused unless BOTH the question and the answer are plainly general:
 *
 *  - nothing with a digit in it (a phone number, a plate, a house number, a price, a time, a reading of the car),
 *  - no e-mail or web address, nothing that reads like a street or an address,
 *  - none of the words that mark a personal matter (a name, a contact, a message, an appointment, where someone lives
 *    or works, a password) in English, French or Arabic,
 *  - none of the names the driver gave (their own, the car's, the assistant's) and nothing the assistant was asked to
 *    remember,
 *  - and nothing over-long (a general answer is short; a paragraph is a conversation about something particular).
 *
 * What the driver dictated, and the back-and-forth of a real conversation, never reach here: only a self-contained
 * question with a self-contained general answer is kept.
 */
object VoicePrivacy {
    /** The longest question that is kept as a cache key. */
    const val MAX_QUESTION_CHARS = 160

    /** The longest answer that is kept; past this it is a discussion, not a reusable general fact. */
    const val MAX_ANSWER_CHARS = 240

    private val DIGITS = Regex("[0-9٠-٩۰-۹]")
    private val ADDRESS_WORDS = Regex(
        "(?i)\\b(street|road|avenue|boulevard|blvd|rue|route de|chemin|impasse|zip|postcode|code postal|apt|apartment|suite)\\b|شارع|نهج|طريق رقم|زنقة",
    )

    /**
     * Words that mark something personal. Matched on the normalized text (lower-case, accents and Arabic marks removed),
     * as whole words for the Latin ones and as substrings for the Arabic ones (Arabic glues prefixes onto the word).
     */
    private val PERSONAL_WORDS = setOf(
        // English
        "name", "named", "contact", "contacts", "phone", "email", "mail", "address", "message", "messages", "sms",
        "text", "texts", "call", "called", "calling", "wife", "husband", "mom", "mum", "mother", "dad", "father",
        "son", "daughter", "boss", "home", "work", "appointment", "appointments", "meeting", "calendar", "schedule",
        "remember", "remembered", "reminder", "remind", "password", "passcode", "pin", "account",
        // French
        "nom", "contact", "telephone", "numero", "adresse", "courriel", "message", "appel", "femme", "mari", "maison",
        "travail", "bureau", "rendez", "reunion", "rappelle", "souviens", "souvenir", "agenda", "mot", "passe",
    )

    private val PERSONAL_PHRASES = listOf(
        "you told me", "i told you", "you said", "my name", "your name", "call me", "text her", "text him",
        "mon nom", "ton nom", "tu m as dit", "je t ai dit", "rendez vous", "mot de passe",
    )

    private val PERSONAL_ARABIC = listOf(
        "اسم", // name
        "تليفون", "هاتف", // phone
        "عنوان", // address
        "رسالة", // message
        "مكالمة", // call
        "زوج", // spouse
        "مرتي", "راجلي", // my wife / my husband (derja)
        "موعد", // appointment
        "اجتماع", // meeting
        "فاكر", // remember (derja)
        "كلمة السر", // password
    )

    /** Base check for one piece of text: no digit, address, e-mail or web address, and some real letters. */
    private fun generalEnough(text: String, maxChars: Int): Boolean {
        val t = text.trim()
        if (t.isEmpty() || t.length > maxChars) return false
        if (DIGITS.containsMatchIn(t)) return false
        if (t.contains('@') || t.contains("http", ignoreCase = true) || t.contains("www.", ignoreCase = true)) return false
        if (ADDRESS_WORDS.containsMatchIn(t)) return false
        if (t.none { it.isLetter() }) return false
        return true
    }

    private fun hasPersonalWord(text: String): Boolean {
        val norm = PhrasePrivacy.normalize(text)
        if (norm.isEmpty()) return false
        if (PERSONAL_PHRASES.any { norm.contains(it) }) return true
        if (PERSONAL_ARABIC.any { text.contains(it) }) return true
        val words = norm.split(' ').filter { it.isNotEmpty() }.toSet()
        return words.any { it in PERSONAL_WORDS }
    }

    /**
     * Whether the answer [answer] to the question [question] may be kept. [personal] holds the driver's own terms (names,
     * remembered facts) that must never appear in a kept clip; each is matched as a normalized substring.
     */
    fun isCacheable(question: String, answer: String, personal: Collection<String>): Boolean {
        if (!generalEnough(question, MAX_QUESTION_CHARS)) return false
        if (!generalEnough(answer, MAX_ANSWER_CHARS)) return false
        if (hasPersonalWord(question) || hasPersonalWord(answer)) return false
        val qn = PhrasePrivacy.normalize(question)
        val an = PhrasePrivacy.normalize(answer)
        for (term in personal) {
            val tn = PhrasePrivacy.normalize(term)
            if (tn.length < 2) continue
            if (qn.contains(tn) || an.contains(tn)) return false
        }
        return true
    }

    /** The lookup key for a question: its normalized words. */
    fun questionKey(question: String): String = PhrasePrivacy.normalize(question)

    /** The identity key for an answer in a language and voice: so the same answer is kept once. */
    fun answerKey(answer: String, language: String, voice: String): String =
        PhrasePrivacy.normalize(answer) + "|" + language + "|" + voice

    /** The words of a question that carry its meaning: the normalized tokens of three letters or more. */
    private fun contentWords(q: String): Set<String> =
        PhrasePrivacy.normalize(q).split(' ').filter { it.length >= 3 }.toSet()

    /**
     * Whether a cached question [stored] is close enough to what was just [asked] to replay its answer. Precise on
     * purpose, so a wrong answer is never played: all the content words of the shorter question must appear in the
     * longer one (a rewording, or polite filler added), and they must share at least one. Any changed content word —
     * "capital of France" vs "capital of Spain", "hot" vs "cold" — is a different question and does not match.
     */
    fun matches(stored: String, asked: String): Boolean {
        val a = contentWords(stored)
        val b = contentWords(asked)
        if (a.isEmpty() || b.isEmpty()) return false
        val shared = a.intersect(b)
        return shared.isNotEmpty() && shared.size == minOf(a.size, b.size)
    }
}
