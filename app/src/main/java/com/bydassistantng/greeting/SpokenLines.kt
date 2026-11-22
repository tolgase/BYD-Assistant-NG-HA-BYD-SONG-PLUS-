package com.bydassistantng.greeting

import kotlin.random.Random

/**
 * Song PLUS 1.7.9: the languages the hand-written lines exist in. The assistant still says them in its own voice and in
 * whatever language it is speaking; a language with no column of its own is given the English line to say in its own words.
 */
enum class LineLanguage(val promptName: String) {
    ENGLISH("English"),
    FRENCH("French"),
    ARABIC("Arabic"),
    TUNISIAN("Tunisian Arabic (Derja)"),
}

/** One line the assistant can say, written by hand in every [LineLanguage]. `{n}` stands for a number the car reported. */
data class SpokenLine(val id: String, val en: String, val fr: String, val ar: String, val tn: String) {
    fun text(language: LineLanguage, value: Int? = null): String {
        val raw = when (language) {
            LineLanguage.ENGLISH -> en
            LineLanguage.FRENCH -> fr
            LineLanguage.ARABIC -> ar
            LineLanguage.TUNISIAN -> tn
        }
        return if (value == null) raw else raw.replace("{n}", value.toString())
    }

    /** Whether the line needs a number to be said. */
    val needsValue: Boolean get() = en.contains("{n}")
}

/**
 * Chooses a line so that the driver does not hear the same one twice running, nor one heard recently while there is
 * still one that was not. [recent] is the ids already said, oldest first. Pure, unit-tested.
 */
object LinePicker {
    /** How many said lines are remembered. */
    const val HISTORY = 14

    fun pick(candidates: List<SpokenLine>, recent: List<String>, random: Random): SpokenLine? {
        if (candidates.isEmpty()) return null
        val fresh = candidates.filter { it.id !in recent }
        if (fresh.isNotEmpty()) return fresh[random.nextInt(fresh.size)]
        // Every one of them was said recently: the one said longest ago, which is never the last one said unless it is
        // the only one there is.
        return candidates.minByOrNull { recent.lastIndexOf(it.id) }
    }

    fun remember(recent: List<String>, id: String, keep: Int = HISTORY): List<String> = (recent.filter { it != id } + id).takeLast(keep)
}

/** What is remembered between two starts of the app, so that a greeting can tell a short stop from a new day. */
interface GreetingMemory {
    /** When the car was last seen moving (wall-clock ms), or null. */
    fun lastMovingAtMs(): Long?

    /** How long the ride had lasted when the car was last seen moving, in minutes. */
    fun lastRideMinutes(): Int?

    fun lastGreetingAtMs(): Long?

    fun recentLines(kind: String): List<String>

    fun saveRecentLines(kind: String, ids: List<String>)

    fun saveGreetingAt(atMs: Long)

    fun saveMoving(atMs: Long, rideMinutes: Int)

    /** Remembers nothing: every greeting is then one for an unknown stop. */
    object None : GreetingMemory {
        override fun lastMovingAtMs(): Long? = null
        override fun lastRideMinutes(): Int? = null
        override fun lastGreetingAtMs(): Long? = null
        override fun recentLines(kind: String): List<String> = emptyList()
        override fun saveRecentLines(kind: String, ids: List<String>) = Unit
        override fun saveGreetingAt(atMs: Long) = Unit
        override fun saveMoving(atMs: Long, rideMinutes: Int) = Unit
    }

    companion object {
        const val GREETING = "greeting"
        const val CALM = "calm"
    }
}
