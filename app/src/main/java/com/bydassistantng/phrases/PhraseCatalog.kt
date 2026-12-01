package com.bydassistantng.phrases

import com.bydassistantng.greeting.LineLanguage

/**
 * Song PLUS 1.7.11: the short, reusable things the assistant says, written by hand in each language, that are worth
 * keeping as Gemini spoke them so that they can still be said — in the same voice — when there is no internet.
 *
 * Only these are ever cached: nothing the driver said, nothing the model made up for one conversation, nothing with a
 * name, a number, a place or a phone number in it ([PhrasePrivacy] checks every line, and the tests check the catalog).
 */
enum class PhraseKind {
    OPENER_MORNING, OPENER_AFTERNOON, OPENER_EVENING, OPENER_NIGHT, OPENER_BACK,
    CLOSER,
    DONE, SENT, FAILED,
    WINDOWS_CLOSED, WINDOWS_OPEN, SUNROOF_CLOSED, SUNROOF_OPEN, TRUNK_OPEN, TRUNK_CLOSED, AC_ON, AC_OFF,
    NO_INTERNET, OFFLINE_COMMANDS, NOT_UNDERSTOOD,
}

/** One cacheable phrase: the same words in every [LineLanguage]. */
data class Phrase(val id: String, val kind: PhraseKind, val en: String, val fr: String, val ar: String, val tn: String) {
    fun text(language: LineLanguage): String = when (language) {
        LineLanguage.ENGLISH -> en
        LineLanguage.FRENCH -> fr
        LineLanguage.ARABIC -> ar
        LineLanguage.TUNISIAN -> tn
    }
}

object PhraseCatalog {
    private fun p(id: String, kind: PhraseKind, en: String, fr: String, ar: String, tn: String) = Phrase(id, kind, en, fr, ar, tn)

    val ALL: List<Phrase> = listOf(
        // Openers: a warm hello for the part of the day, and one for coming back.
        p("open.morning.1", PhraseKind.OPENER_MORNING, "Good morning! Lovely to see you.", "Bonjour ! Ça fait plaisir de vous voir.", "صباح الخير! سعيد برؤيتك.", "صباح الخير! فرحت برشا كي شفتك."),
        p("open.morning.2", PhraseKind.OPENER_MORNING, "Morning! Let's have a good day.", "Bonjour ! Passons une belle journée.", "صباح النور! لنقضِ يوماً جميلاً.", "صباح النور! إن شاء الله نهار زين."),
        p("open.afternoon.1", PhraseKind.OPENER_AFTERNOON, "Good afternoon! Nice to have you back.", "Bon après-midi ! Content de vous retrouver.", "مساء الخير! سعيد بعودتك.", "عسلامة! مرحبا بيك."),
        p("open.afternoon.2", PhraseKind.OPENER_AFTERNOON, "Hello again! Ready when you are.", "Rebonjour ! Prêt quand vous l'êtes.", "أهلاً من جديد! جاهز متى شئت.", "أهلا! حاضر وقت ما تحب."),
        p("open.evening.1", PhraseKind.OPENER_EVENING, "Good evening! Glad you're here.", "Bonsoir ! Ravi de vous voir.", "مساء الخير! سعيد بوجودك.", "مسا الخير! فرحان بيك."),
        p("open.evening.2", PhraseKind.OPENER_EVENING, "Good evening. Let's take it easy.", "Bonsoir. On y va tranquillement.", "مساء الخير. لنمضِ على مهل.", "مسا الخير. نمشيو بالشوية."),
        p("open.night.1", PhraseKind.OPENER_NIGHT, "Hello! A quiet night for a drive.", "Bonsoir ! Une nuit calme pour rouler.", "أهلاً! ليلة هادئة للقيادة.", "أهلا! ليلة رايضة للدورة."),
        p("open.back.1", PhraseKind.OPENER_BACK, "Welcome back!", "Bon retour !", "أهلاً بعودتك!", "مرحبا بيك!"),
        p("open.back.2", PhraseKind.OPENER_BACK, "There you are. Let's carry on.", "Vous revoilà. On continue.", "ها قد عدت. لنكمل.", "هاك جيت. نكملو."),
        // Closers.
        p("close.1", PhraseKind.CLOSER, "Have a good drive.", "Bonne route.", "رحلة موفّقة.", "ثنية سالمة."),
        p("close.2", PhraseKind.CLOSER, "Drive safely.", "Soyez prudent sur la route.", "قُد بأمان.", "سوق بالشوية."),
        p("close.3", PhraseKind.CLOSER, "I'm here if you need me.", "Je suis là si vous avez besoin.", "أنا هنا إن احتجت إليّ.", "أنا هوني كان تستحقني."),
        // Car commands, said only after the car itself has reported the new state.
        p("done.1", PhraseKind.DONE, "Done.", "C'est fait.", "تمّ.", "تعملت."),
        p("done.2", PhraseKind.DONE, "All done.", "Voilà, c'est fait.", "تمّ ذلك.", "هاو تعمل."),
        p("sent.1", PhraseKind.SENT, "I've sent it to the car.", "C'est envoyé à la voiture.", "أرسلتُ الأمر إلى السيارة.", "بعثتها للكرهبة."),
        p("failed.1", PhraseKind.FAILED, "Sorry, that didn't work.", "Désolé, ça n'a pas marché.", "عذراً، لم ينجح ذلك.", "سامحني، ما خدمتش."),
        p("windows.closed", PhraseKind.WINDOWS_CLOSED, "The windows are closed.", "Les vitres sont fermées.", "النوافذ مغلقة.", "البلارات مسكرين."),
        p("windows.open", PhraseKind.WINDOWS_OPEN, "The window is open.", "La vitre est ouverte.", "النافذة مفتوحة.", "البلارة محلولة."),
        p("sunroof.closed", PhraseKind.SUNROOF_CLOSED, "The sunroof is closed.", "Le toit ouvrant est fermé.", "فتحة السقف مغلقة.", "الطاقة متاع السقف مسكرة."),
        p("sunroof.open", PhraseKind.SUNROOF_OPEN, "The sunroof is open.", "Le toit ouvrant est ouvert.", "فتحة السقف مفتوحة.", "الطاقة متاع السقف محلولة."),
        p("trunk.open", PhraseKind.TRUNK_OPEN, "The boot is open.", "Le coffre est ouvert.", "صندوق السيارة مفتوح.", "الكوفر محلول."),
        p("trunk.closed", PhraseKind.TRUNK_CLOSED, "The boot is closed.", "Le coffre est fermé.", "صندوق السيارة مغلق.", "الكوفر مسكّر."),
        p("ac.on", PhraseKind.AC_ON, "The air conditioning is on.", "La climatisation est allumée.", "المكيّف يعمل.", "الكليماتيزور يخدم."),
        p("ac.off", PhraseKind.AC_OFF, "The air conditioning is off.", "La climatisation est éteinte.", "المكيّف متوقّف.", "الكليماتيزور مطفي."),
        // When the internet is gone.
        p("offline.1", PhraseKind.NO_INTERNET, "I can't reach the internet right now.", "Je n'arrive pas à joindre internet pour le moment.", "لا أستطيع الوصول إلى الإنترنت الآن.", "ما نجمش نوصل للإنترنت توا."),
        p("offline.2", PhraseKind.OFFLINE_COMMANDS, "No internet, but I can still do car commands.", "Pas d'internet, mais je peux encore commander la voiture.", "لا يوجد إنترنت، لكن ما زال بإمكاني تنفيذ أوامر السيارة.", "ما فماش إنترنت، أما نجم نخدم أوامر الكرهبة."),
        p("offline.3", PhraseKind.NOT_UNDERSTOOD, "Sorry, I didn't catch that.", "Désolé, je n'ai pas compris.", "عذراً، لم أفهم ذلك.", "سامحني، ما فهمتش."),
    )

    private val byId = ALL.associateBy { it.id }

    fun byId(id: String): Phrase? = byId[id]

    fun ofKind(kind: PhraseKind): List<Phrase> = ALL.filter { it.kind == kind }

    /** The phrases worth having before the internet goes: the greeting's, the confirmations, and the error lines. */
    val PREWARM: List<Phrase> get() = ALL
}
