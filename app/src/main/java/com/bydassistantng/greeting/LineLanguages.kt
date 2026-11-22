package com.bydassistantng.greeting

import com.bydassistantng.data.ArabicDialect
import com.bydassistantng.data.AssistantLanguage

/** Which column of the hand-written lines suits the language the assistant speaks. Pure, unit-tested. */
object LineLanguages {
    /**
     * [assistant] and [dialect] are the settings; [appLanguage] is the language code of the app's screens, used when the
     * assistant follows the driver ([AssistantLanguage.AUTO]) and nobody has spoken yet. A language without a column of
     * its own (Russian, Polish, Indonesian) gets the English line, which the assistant then says in that language.
     */
    fun resolve(assistant: AssistantLanguage, dialect: ArabicDialect, appLanguage: String): LineLanguage = when (assistant) {
        AssistantLanguage.FRENCH -> LineLanguage.FRENCH
        AssistantLanguage.ARABIC -> arabic(dialect)
        AssistantLanguage.AUTO -> when (appLanguage) {
            "ar" -> arabic(dialect)
            "fr" -> LineLanguage.FRENCH
            else -> LineLanguage.ENGLISH
        }
        else -> LineLanguage.ENGLISH
    }

    private fun arabic(dialect: ArabicDialect): LineLanguage =
        if (dialect == ArabicDialect.TUNISIAN || dialect == ArabicDialect.MAGHREBI) LineLanguage.TUNISIAN else LineLanguage.ARABIC
}
