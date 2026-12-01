package com.bydassistantng.greeting

import org.junit.Assert.assertTrue
import org.junit.Test

/** Song PLUS 1.7.11: every kind of greeting is told it only speaks, warmly, briefly and in its own words. */
class GreetingOnlySpeaksTest {
    private val time = GreetingPrompt.TimeOfDay(9, 30)
    private val line = GreetingPrompt.Opener("Good morning! Glad to see you.", "English")

    private fun all(): List<String> = listOf(
        GreetingPrompt.build(GreetingPrompt.PartOfDay.MORNING, time, 22, "English", false, null, line),
        GreetingPrompt.build(GreetingPrompt.PartOfDay.MORNING, time, 22, "French", true, null, line.copy(brief = true)),
        GreetingPrompt.build(GreetingPrompt.PartOfDay.MORNING, time, 22, null, false, GreetingPrompt.Summary(batteryPercent = 15), line),
    )

    @Test
    fun noGreetingMayChangeAnythingInTheCar() {
        all().forEach { assertTrue(it, it.contains("do not use any tool that changes anything in the car")) }
    }

    @Test
    fun everyGreetingAsksForAWarmShortVariedDelivery() {
        all().forEach {
            assertTrue(it, it.contains("genuinely happy to see them"))
            assertTrue(it, it.contains("does not sound the same as yesterday"))
            assertTrue(it, it.contains("Under thirty words"))
        }
    }

    @Test
    fun thereAreEnoughLinesForEveryPartOfTheDayToVaryFromDayToDay() {
        GreetingComposer.DayPart.entries.forEach { assertTrue(it.name, GreetingLines.forPart(it).size >= 5) }
        assertTrue(GreetingLines.ALL.size >= 60)
    }
}
