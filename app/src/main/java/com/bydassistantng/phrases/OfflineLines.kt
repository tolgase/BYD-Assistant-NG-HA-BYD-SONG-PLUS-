package com.bydassistantng.phrases

import kotlin.random.Random

/**
 * Song PLUS 1.7.11: what is said when there is no internet, built only from the cached phrases. Pure, unit-tested.
 */
object OfflineLines {
    /** The opener kind for the hour of the day (or for coming back after a stop). */
    fun openerKind(hour: Int, back: Boolean): PhraseKind = when {
        back -> PhraseKind.OPENER_BACK
        hour in 5..11 -> PhraseKind.OPENER_MORNING
        hour in 12..17 -> PhraseKind.OPENER_AFTERNOON
        hour in 18..21 -> PhraseKind.OPENER_EVENING
        else -> PhraseKind.OPENER_NIGHT
    }

    /**
     * The offline greeting: an opener that suits the moment and, when one is cached, a closer — at most two short
     * phrases. [cached] says whether a phrase is in the cache. Empty when no opener is cached: then there is no greeting
     * (it is not worth a robot voice). Never anything that does something to the car.
     */
    fun greeting(hour: Int, back: Boolean, cached: (Phrase) -> Boolean, random: Random): List<Phrase> {
        val wanted = openerKind(hour, back)
        // The opener for the moment, else any hello that is not tied to another part of the day.
        val openers = PhraseCatalog.ofKind(wanted).filter(cached).ifEmpty {
            (PhraseCatalog.ofKind(PhraseKind.OPENER_BACK) + PhraseCatalog.ofKind(PhraseKind.OPENER_AFTERNOON)).filter(cached)
        }
        if (openers.isEmpty()) return emptyList()
        val opener = openers[random.nextInt(openers.size)]
        val closers = PhraseCatalog.ofKind(PhraseKind.CLOSER).filter(cached)
        return if (closers.isEmpty()) listOf(opener) else listOf(opener, closers[random.nextInt(closers.size)])
    }

    /** How an offline car command ended, as far as the confirmation is concerned. */
    enum class Result {
        /** Every action was accepted and the car read the new state back. */
        CONFIRMED,

        /** Accepted, but the car gives no reading to check it by. */
        SENT,

        /** At least one action was refused or failed. */
        FAILED,
    }

    /**
     * Whether a car's answer to a command confirms it: the car itself reported the new value ("confirmed: …"). Anything
     * else (accepted, sent, under way) is not a read-back, and does not earn a "done".
     */
    fun isReadBack(note: String?): Boolean = note?.trimStart()?.startsWith("confirmed", ignoreCase = true) == true

    /** The phrase kinds to say for [result] of [actions] (command id to value), the most specific first. */
    fun confirmationKinds(actions: List<Pair<String, String>>, result: Result): List<PhraseKind> = when (result) {
        Result.FAILED -> listOf(PhraseKind.FAILED)
        Result.SENT -> listOf(PhraseKind.SENT)
        Result.CONFIRMED -> listOfNotNull(specific(actions), PhraseKind.DONE)
    }

    private fun specific(actions: List<Pair<String, String>>): PhraseKind? {
        if (actions.isEmpty()) return null
        val ids = actions.map { it.first }
        val values = actions.map { it.second }.toSet()
        val value = values.singleOrNull() ?: return null
        return when {
            ids.all { it.startsWith("window.") } && value == "close" -> PhraseKind.WINDOWS_CLOSED
            ids.size == 1 && ids[0].startsWith("window.") && value == "open" -> PhraseKind.WINDOWS_OPEN
            ids == listOf("sunroof") && value == "close" -> PhraseKind.SUNROOF_CLOSED
            ids == listOf("sunroof") && value == "open" -> PhraseKind.SUNROOF_OPEN
            ids == listOf("trunk") && value == "open" -> PhraseKind.TRUNK_OPEN
            ids == listOf("trunk") && value == "close" -> PhraseKind.TRUNK_CLOSED
            ids == listOf("ac.power") && value == "on" -> PhraseKind.AC_ON
            ids == listOf("ac.power") && value == "off" -> PhraseKind.AC_OFF
            else -> null
        }
    }

    /** The first of [kinds] that has a cached phrase, as one phrase; null when none has. */
    fun pick(kinds: List<PhraseKind>, cached: (Phrase) -> Boolean, random: Random): Phrase? {
        for (kind in kinds) {
            val have = PhraseCatalog.ofKind(kind).filter(cached)
            if (have.isNotEmpty()) return have[random.nextInt(have.size)]
        }
        return null
    }
}
