package com.bydassistantng.phrases

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Song PLUS 1.7.12: nothing personal ever reaches the dynamic voice cache, and only the right answer is replayed. */
class VoicePrivacyTest {

    private val noPersonal = emptyList<String>()

    @Test
    fun aPlainGeneralQuestionAndAnswerMayBeKept() {
        assertTrue(VoicePrivacy.isCacheable("What is the capital of France?", "The capital of France is Paris.", noPersonal))
        assertTrue(VoicePrivacy.isCacheable("How do you say thank you in French?", "You say merci.", noPersonal))
        assertTrue(VoicePrivacy.isCacheable("Thanks a lot", "You're welcome, glad to help.", noPersonal))
    }

    @Test
    fun anythingWithADigitIsNeverKept() {
        assertFalse(VoicePrivacy.isCacheable("What time is it?", "It is 10 o'clock.", noPersonal))
        assertFalse(VoicePrivacy.isCacheable("What is my battery?", "Your battery is at 80 percent.", noPersonal))
        assertFalse(VoicePrivacy.isCacheable("كم الساعة؟", "الساعة ١٠.", noPersonal))
    }

    @Test
    fun emailsWebAddressesAndStreetsAreNeverKept() {
        assertFalse(VoicePrivacy.isCacheable("What's the site?", "See www.example.com.", noPersonal))
        assertFalse(VoicePrivacy.isCacheable("His mail?", "Write to someone@example.com.", noPersonal))
        assertFalse(VoicePrivacy.isCacheable("Where to?", "Head to Rue de la République.", noPersonal))
    }

    @Test
    fun personalMattersAreNeverKept() {
        assertFalse(VoicePrivacy.isCacheable("What is my name?", "Your name is on file.", noPersonal))
        assertFalse(VoicePrivacy.isCacheable("Call my wife", "Calling now.", noPersonal))
        assertFalse(VoicePrivacy.isCacheable("Read my message", "The message says hello.", noPersonal))
        assertFalse(VoicePrivacy.isCacheable("My next appointment?", "It is tomorrow.", noPersonal))
        assertFalse(VoicePrivacy.isCacheable("What's the password?", "The password is secret.", noPersonal))
        assertFalse(VoicePrivacy.isCacheable("ما هو عنواني؟", "عنوانك محفوظ.", noPersonal))
    }

    @Test
    fun theDriversOwnTermsAreNeverKept() {
        val personal = listOf("Haroun", "Lightning", "Jarvis")
        assertFalse(VoicePrivacy.isCacheable("Who is Haroun?", "Haroun is a great person.", personal))
        assertFalse(VoicePrivacy.isCacheable("What is Lightning?", "Lightning is fast.", personal))
        // A general answer that does not touch any of those terms is fine.
        assertTrue(VoicePrivacy.isCacheable("What is a comet?", "A comet is an icy body in space.", personal))
    }

    @Test
    fun longParagraphsAreNotKept() {
        val long = "x ".repeat(VoicePrivacy.MAX_ANSWER_CHARS)
        assertFalse(VoicePrivacy.isCacheable("Tell me a story", long, noPersonal))
    }

    @Test
    fun aQuestionMatchesAReWordingButNotAChangedWord() {
        assertTrue(VoicePrivacy.matches("what is the capital of france", "capital of france"))
        assertTrue(VoicePrivacy.matches("capital of france", "please tell me the capital of france"))
        // A different content word is a different question.
        assertFalse(VoicePrivacy.matches("what is the capital of france", "what is the capital of spain"))
        assertFalse(VoicePrivacy.matches("is it hot today", "is it cold today"))
        // Nothing in common does not match.
        assertFalse(VoicePrivacy.matches("capital of france", "how tall is everest"))
    }
}
