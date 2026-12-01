package com.bydassistantng.greeting

import com.bydassistantng.data.ArabicDialect
import com.bydassistantng.data.AssistantLanguage
import com.bydassistantng.drive.CalmLines
import com.bydassistantng.drive.DriveTip
import com.bydassistantng.drive.DriveTipPrompt
import com.bydassistantng.drive.TipKind
import com.bydassistantng.greeting.GreetingComposer.DayPart
import com.bydassistantng.greeting.GreetingComposer.RemarkKind
import com.bydassistantng.greeting.GreetingComposer.StopKind
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The greeting's opening line: which one for which moment, never the same twice running, and no invented reading. */
class GreetingLinesTest {
    private val min = 60_000L
    private val hour = 60 * min

    // ── The part of the day ──────────────────────────────────────────────────────────────────

    @Test
    fun theHourFallsInTheRightPartOfTheDay() {
        val expected = mapOf(
            4 to DayPart.EARLY_MORNING, 6 to DayPart.EARLY_MORNING,
            7 to DayPart.MORNING, 11 to DayPart.MORNING,
            12 to DayPart.NOON, 13 to DayPart.NOON,
            14 to DayPart.AFTERNOON, 17 to DayPart.AFTERNOON,
            18 to DayPart.EVENING, 21 to DayPart.EVENING,
            22 to DayPart.LATE_NIGHT, 23 to DayPart.LATE_NIGHT, 0 to DayPart.LATE_NIGHT, 3 to DayPart.LATE_NIGHT,
        )
        expected.forEach { (h, part) -> assertEquals("hour $h", part, GreetingComposer.dayPart(h)) }
        // Every hour has a part, and an hour off the clock does not throw.
        (0..23).forEach { GreetingComposer.dayPart(it) }
        assertEquals(DayPart.LATE_NIGHT, GreetingComposer.dayPart(24))
        assertEquals(DayPart.LATE_NIGHT, GreetingComposer.dayPart(-1))
    }

    @Test
    fun theOpenerComesFromThePartOfTheDay() {
        DayPart.entries.forEach { part ->
            val h = (0..23).first { GreetingComposer.dayPart(it) == part }
            // A Wednesday: no line of its own.
            val c = GreetingComposer.compose(GreetingComposer.Context(h, 3, StopKind.FIRST_OF_DAY), emptyList(), Random(1))
            assertTrue("$part: ${c.opener.id}", c.opener in GreetingLines.forPart(part))
            assertFalse(c.brief)
        }
    }

    @Test
    fun aDayOfTheWeekAddsItsOwnLinesAtItsOwnTime() {
        assertTrue(GreetingComposer.candidates(GreetingComposer.Context(8, 1)).containsAll(GreetingLines.MONDAY))
        assertFalse(GreetingComposer.candidates(GreetingComposer.Context(19, 1)).any { it in GreetingLines.MONDAY })
        assertTrue(GreetingComposer.candidates(GreetingComposer.Context(18, 5)).containsAll(GreetingLines.FRIDAY))
        assertTrue(GreetingComposer.candidates(GreetingComposer.Context(10, 6)).containsAll(GreetingLines.WEEKEND))
        assertTrue(GreetingComposer.candidates(GreetingComposer.Context(15, 7)).containsAll(GreetingLines.WEEKEND))
        assertFalse(GreetingComposer.candidates(GreetingComposer.Context(10, 3)).any { it in GreetingLines.MONDAY + GreetingLines.FRIDAY + GreetingLines.WEEKEND })
    }

    // ── Variety ──────────────────────────────────────────────────────────────────────────────

    @Test
    fun theSameLineIsNeverSaidTwiceRunningNorAgainWhileAnotherIsUnsaid() {
        for (seed in 1..20) {
            val random = Random(seed)
            var recent = emptyList<String>()
            val said = ArrayList<String>()
            // A plain weekday morning: four lines fit.
            repeat(60) {
                val c = GreetingComposer.compose(GreetingComposer.Context(9, 3, StopKind.FIRST_OF_DAY), recent, random)
                said += c.opener.id
                c.ids.forEach { id -> recent = LinePicker.remember(recent, id) }
            }
            said.zipWithNext().forEach { (a, b) -> assertNotEquals("seed $seed: $a twice running", a, b) }
            // Four lines fit, so any four in a row are four different ones.
            said.windowed(GreetingLines.MORNING.size).forEach { w -> assertEquals("seed $seed: $w", w.size, w.toSet().size) }
            assertEquals(GreetingLines.MORNING.map { it.id }.toSet(), said.toSet())
        }
    }

    @Test
    fun theFirstLineIsNotAlwaysTheSameOne() {
        val first = (1..60).map { GreetingComposer.compose(GreetingComposer.Context(9, 3), emptyList(), Random(it)).opener.id }.toSet()
        assertTrue("only $first", first.size >= 3)
    }

    @Test
    fun theLastLineSaidIsNotChosenEvenWhenEveryLineWasSaidLately() {
        val pool = GreetingLines.SHORT_STOP
        val recent = pool.map { it.id }
        repeat(30) { assertEquals(pool.first().id, LinePicker.pick(pool, recent, Random(it))!!.id) }
        // A single line can only be itself; no line at all is no line.
        assertEquals(pool[0], LinePicker.pick(listOf(pool[0]), listOf(pool[0].id), Random(1)))
        assertNull(LinePicker.pick(emptyList(), emptyList(), Random(1)))
    }

    @Test
    fun whatWasSaidIsRememberedOldestFirstAndOnlySoFar() {
        var recent = emptyList<String>()
        (1..30).forEach { recent = LinePicker.remember(recent, "line.$it") }
        assertEquals(LinePicker.HISTORY, recent.size)
        assertEquals("line.30", recent.last())
        assertEquals(listOf("b", "a"), LinePicker.remember(listOf("a", "b"), "a"))
    }

    // ── Stops ────────────────────────────────────────────────────────────────────────────────

    @Test
    fun aStopIsShortLongOrTheFirstStartOfTheDay() {
        // 10:00 on some day, in a place one hour ahead of UTC.
        val zone = hour
        val now = 20_000L * 24 * hour + 9 * hour
        assertEquals(StopKind.UNKNOWN, GreetingComposer.classifyStop(now, null, null, zone))
        assertEquals(StopKind.SHORT_STOP, GreetingComposer.classifyStop(now, now - 5 * min, now - 40 * min, zone))
        assertEquals(StopKind.SHORT_STOP, GreetingComposer.classifyStop(now, now - 29 * min, null, zone))
        assertEquals(StopKind.LONG_STOP, GreetingComposer.classifyStop(now, now - 31 * min, now - 2 * hour, zone))
        assertEquals(StopKind.LONG_STOP, GreetingComposer.classifyStop(now, null, now - 3 * hour, zone))
        assertEquals(StopKind.FIRST_OF_DAY, GreetingComposer.classifyStop(now, now - 14 * hour, now - 15 * hour, zone))
        assertEquals(StopKind.FIRST_OF_DAY, GreetingComposer.classifyStop(now, null, now - 3 * 24 * hour, zone))
    }

    @Test
    fun theDayTurnsAtFourInTheMorning() {
        val midnight = 20_000L * 24 * hour
        // Home at 23:30, out again at 01:00: still the same day. Out again at 07:00: a new one.
        assertEquals(StopKind.LONG_STOP, GreetingComposer.classifyStop(midnight + hour, midnight - 2 * hour, midnight - 3 * hour, 0))
        assertEquals(StopKind.FIRST_OF_DAY, GreetingComposer.classifyStop(midnight + 7 * hour, midnight - 2 * hour, midnight - 3 * hour, 0))
        // Even a short stop after midnight is a short stop.
        assertEquals(StopKind.SHORT_STOP, GreetingComposer.classifyStop(midnight + 5 * min, midnight - 5 * min, null, 0))
    }

    @Test
    fun aClockThatWentBackIsNotBelieved() {
        val now = 20_000L * 24 * hour
        assertEquals(StopKind.UNKNOWN, GreetingComposer.classifyStop(now, now + hour, now + 2 * hour, 0))
        assertEquals(StopKind.LONG_STOP, GreetingComposer.classifyStop(now + 12 * hour, now + 30 * hour, now + 11 * hour, 0))
    }

    @Test
    fun aShortStopGetsOneLineOfWelcomeAndNoRemark() {
        val c = GreetingComposer.compose(
            GreetingComposer.Context(9, 3, StopKind.SHORT_STOP, stoppedMinutes = 6, batteryPercent = 12, outsideCelsius = 40),
            emptyList(),
            Random(3),
        )
        assertTrue(c.brief)
        assertTrue(c.opener in GreetingLines.SHORT_STOP)
        assertNull(c.remark)
    }

    @Test
    fun comingBackLaterTheSameDayIsAWelcomeBackOrTheTimeOfDay() {
        val fit = GreetingComposer.candidates(GreetingComposer.Context(19, 3, StopKind.LONG_STOP, stoppedMinutes = 200))
        assertEquals((GreetingLines.LONG_STOP + GreetingLines.EVENING).toSet(), fit.toSet())
    }

    @Test
    fun aLongRideJustBeforeTheStopIsWorthAWord() {
        val after = GreetingComposer.candidates(GreetingComposer.Context(15, 3, StopKind.LONG_STOP, stoppedMinutes = 45, lastRideMinutes = 95))
        assertTrue(after.containsAll(GreetingLines.AFTER_LONG_RIDE))
        // Not after a short ride, not when the ride was hours ago, not when its length is unknown, never first thing in the day.
        fun none(c: GreetingComposer.Context) = assertFalse(GreetingComposer.candidates(c).any { it in GreetingLines.AFTER_LONG_RIDE })
        none(GreetingComposer.Context(15, 3, StopKind.LONG_STOP, stoppedMinutes = 45, lastRideMinutes = 20))
        none(GreetingComposer.Context(15, 3, StopKind.LONG_STOP, stoppedMinutes = 400, lastRideMinutes = 95))
        none(GreetingComposer.Context(15, 3, StopKind.LONG_STOP, stoppedMinutes = 45, lastRideMinutes = null))
        none(GreetingComposer.Context(15, 3, StopKind.LONG_STOP, stoppedMinutes = null, lastRideMinutes = 95))
        none(GreetingComposer.Context(8, 3, StopKind.FIRST_OF_DAY, stoppedMinutes = 45, lastRideMinutes = 95))
    }

    // ── Real readings only ───────────────────────────────────────────────────────────────────

    @Test
    fun withNoReadingThereIsNoRemarkAndNoNumber() {
        for (stop in StopKind.entries) for (h in 0..23) {
            val c = GreetingComposer.compose(GreetingComposer.Context(h, 3, stop), emptyList(), Random(h))
            assertNull("$stop $h", c.remark)
            assertNull(c.remarkValue)
            LineLanguage.entries.forEach { lang ->
                assertFalse(c.openerText(lang), c.openerText(lang).contains(Regex("[0-9٠-٩{}]")))
                assertNull(c.remarkText(lang))
            }
        }
    }

    @Test
    fun aRemarkSaysTheReadingItWasGivenAndNoOther() {
        val cases = listOf(
            GreetingComposer.Context(9, 3, batteryPercent = 14) to (RemarkKind.BATTERY_LOW to 14),
            GreetingComposer.Context(9, 3, batteryPercent = 55, fuelRangeKm = 62) to (RemarkKind.FUEL_LOW to 62),
            GreetingComposer.Context(15, 3, outsideCelsius = 38) to (RemarkKind.HOT to 38),
            GreetingComposer.Context(7, 3, outsideCelsius = 4) to (RemarkKind.COLD to 4),
            GreetingComposer.Context(9, 3, batteryPercent = 97, outsideCelsius = 12) to (RemarkKind.BATTERY_FULL to 97),
            GreetingComposer.Context(9, 3, batteryPercent = 60, fuelRangeKm = 700, outsideCelsius = 22) to (RemarkKind.NICE to 22),
        )
        cases.forEach { (context, expected) ->
            val c = GreetingComposer.compose(context, emptyList(), Random(5))
            assertEquals(expected.first, c.remarkKind)
            assertEquals(expected.second, c.remarkValue)
            LineLanguage.entries.forEach { lang ->
                val text = c.remarkText(lang)!!
                assertTrue(text, text.contains(expected.second.toString()))
                assertFalse(text, text.contains("{"))
                assertEquals(text, listOf(expected.second.toString()), Regex("[0-9]+").findAll(text).map { it.value }.toList())
            }
        }
    }

    @Test
    fun anOrdinaryOrImpossibleReadingGetsNoRemark() {
        assertNull(GreetingComposer.remarkFor(GreetingComposer.Context(9, 3, batteryPercent = 60, fuelRangeKm = 500, outsideCelsius = 12)))
        assertNull(GreetingComposer.remarkFor(GreetingComposer.Context(9, 3, batteryPercent = 250, fuelRangeKm = -1, outsideCelsius = 200)))
        assertNull(GreetingComposer.compose(GreetingComposer.Context(9, 3, batteryPercent = 10), emptyList(), Random(1), withRemark = false).remark)
    }

    @Test
    fun aRemarkIsNotTheOneSaidLastTime() {
        var recent = emptyList<String>()
        val said = (1..10).map {
            val c = GreetingComposer.compose(GreetingComposer.Context(15, 3, outsideCelsius = 36), recent, Random(it))
            c.ids.forEach { id -> recent = LinePicker.remember(recent, id) }
            c.remark!!.id
        }
        said.zipWithNext().forEach { (a, b) -> assertNotEquals(a, b) }
    }

    // ── The lines themselves ─────────────────────────────────────────────────────────────────

    @Test
    fun everyLineIsWrittenInEveryLanguageAndHasItsOwnId() {
        val all = GreetingLines.ALL + CalmLines.ALL
        assertEquals(all.size, all.map { it.id }.toSet().size)
        all.forEach { line ->
            LineLanguage.entries.forEach { lang ->
                val text = line.text(lang)
                assertTrue("${line.id} $lang", text.isNotBlank())
                assertEquals("${line.id} $lang", line.needsValue, text.contains("{n}"))
                // Nothing is asked: the greeting and the calming word do not wait for an answer.
                assertFalse("${line.id} $lang", text.contains('?') || text.contains('؟'))
                // A number is only ever one the car gave.
                assertFalse("${line.id} $lang", text.replace("{n}", "").contains(Regex("[0-9٠-٩]")))
            }
            // Arabic is written in Arabic, the others in Latin letters.
            assertTrue(line.id, line.ar.any { it in '؀'..'ۿ' } && line.tn.any { it in '؀'..'ۿ' })
            assertFalse(line.id, line.en.any { it in '؀'..'ۿ' } || line.fr.any { it in '؀'..'ۿ' })
        }
        // Enough of them for the driver not to know them by heart within a week.
        assertTrue(GreetingLines.ALL.size >= 50)
        DayPart.entries.forEach { assertTrue(GreetingLines.forPart(it).size >= 4) }
        RemarkKind.entries.forEach { kind -> assertTrue(GreetingLines.remarks(kind).size >= 2 && GreetingLines.remarks(kind).all { it.needsValue }) }
    }

    // ── What the assistant is told ───────────────────────────────────────────────────────────

    private val time = GreetingPrompt.TimeOfDay(8, 5)

    @Test
    fun thePlainGreetingOpensWithTheLineThenTheRemarkAndNeverTheTime() {
        // Song PLUS 1.7.10: no clock time in the everyday greeting (it sounded like a dashboard, not a person).
        val opener = GreetingPrompt.Opener("Morning! Fresh day, fresh start — let's go.", "English", remark = "The battery is at 96 percent — we could go a long way on that.")
        val prompt = GreetingPrompt.build(GreetingPrompt.PartOfDay.MORNING, time, 24, null, false, null, opener)
        assertTrue(prompt, prompt.contains("«Morning! Fresh day, fresh start — let's go.»"))
        assertFalse(prompt, prompt.contains("08:05"))
        assertTrue(prompt, prompt.contains("Do not say the time"))
        assertTrue(prompt, prompt.contains("«The battery is at 96 percent"))
        assertTrue(prompt.indexOf("Fresh day") < prompt.indexOf("96 percent"))
        // The remark stands in for the bare temperature.
        assertFalse(prompt, prompt.contains("24 degrees Celsius"))
        assertTrue(prompt, prompt.contains("Do not ask them anything"))
    }

    @Test
    fun withoutARemarkTheTemperatureIsSaidAsBeforeAndLeftOutWhenUnknown() {
        val opener = GreetingPrompt.Opener("Good evening! Glad you're here.", "English")
        assertTrue(GreetingPrompt.build(GreetingPrompt.PartOfDay.EVENING, time, 19, null, false, null, opener).contains("19 degrees Celsius outside"))
        val unknown = GreetingPrompt.build(GreetingPrompt.PartOfDay.EVENING, time, null, null, false, null, opener)
        assertFalse(unknown, unknown.contains("degrees"))
        assertTrue(unknown, unknown.contains("«Good evening! Glad you're here.»"))
    }

    @Test
    fun afterAShortStopOnlyTheLineIsSaid() {
        val opener = GreetingPrompt.Opener("Déjà de retour — on continue.", "French", brief = true)
        val summary = GreetingPrompt.Summary(batteryPercent = 80, electricRangeKm = 90, fuelRangeKm = 600, insideCelsius = 31, place = "Monastir")
        val prompt = GreetingPrompt.build(GreetingPrompt.PartOfDay.MORNING, time, 24, "French", true, summary, opener)
        assertTrue(prompt, prompt.contains("short stop"))
        assertTrue(prompt, prompt.contains("«Déjà de retour — on continue.»"))
        assertTrue(prompt, prompt.contains("written in French"))
        listOf("08:05", "80 percent", "600", "24", "Monastir", "cool the cabin").forEach { assertFalse("$it in $prompt", prompt.contains(it)) }
        assertTrue(prompt, prompt.contains("Speak in French."))
        assertTrue(prompt, prompt.contains("remembered notes"))
    }

    @Test
    fun theWelcomeSummaryOpensWithTheLineAndOnlySaysWhatNeedsAttention() {
        val opener = GreetingPrompt.Opener("صباح الخير! فرحت كي شفتك.", "Tunisian Arabic (Derja)")
        val fine = GreetingPrompt.build(GreetingPrompt.PartOfDay.MORNING, time, 24, null, false, GreetingPrompt.Summary(batteryPercent = 80, electricRangeKm = 90, fuelRangeKm = 600), opener)
        assertTrue(fine, fine.contains("«صباح الخير! فرحت كي شفتك.»"))
        assertFalse(fine, fine.contains("80 percent"))
        assertFalse(fine, fine.contains("08:05"))
        assertFalse(fine, fine.contains("a good morning"))
        assertTrue(fine, fine.contains("All is well with the car"))
        val low = GreetingPrompt.build(GreetingPrompt.PartOfDay.MORNING, time, 24, null, false, GreetingPrompt.Summary(batteryPercent = 12, electricRangeKm = 20), opener)
        assertTrue(low, low.contains("12 percent"))
    }

    @Test
    fun withoutAnOpenerTheGreetingIsExactlyWhatItWas() {
        val before = GreetingPrompt.build(GreetingPrompt.PartOfDay.MORNING, time, 24, "English", true)
        assertEquals(before, GreetingPrompt.build(GreetingPrompt.PartOfDay.MORNING, time, 24, "English", true, null, null))
        assertTrue(before.contains("a good morning") && before.contains("24 degrees Celsius outside"))
    }

    @Test
    fun theCalmingWordIsOneGivenLineWithNoNumberAndNoWarning() {
        val tip = DriveTip(TipKind.CALM, "at or above 130 km/h for 90 seconds, now about 138 km/h", "بالشوية بالشوية، الثنية ما تهربش.", "Tunisian Arabic (Derja)")
        val prompt = DriveTipPrompt.build(tip, null)
        assertTrue(prompt, prompt.contains("«بالشوية بالشوية، الثنية ما تهربش.»"))
        assertTrue(prompt, prompt.contains("ONE short, warm sentence"))
        assertTrue(prompt, prompt.contains("do not say any number"))
        assertTrue(prompt, prompt.contains("never a warning"))
        // It is not the fuel-saving remark about speed.
        assertFalse(prompt, prompt.contains("100 to 110"))
        // With no line at hand the assistant still knows what to do.
        assertTrue(DriveTipPrompt.build(DriveTip(TipKind.CALM, "about 152 km/h"), "French").contains("Speak in French."))
    }

    // ── Which language the lines are taken in ────────────────────────────────────────────────

    @Test
    fun theLinesFollowTheLanguageTheAssistantSpeaks() {
        assertEquals(LineLanguage.FRENCH, LineLanguages.resolve(AssistantLanguage.FRENCH, ArabicDialect.MATCH, "en"))
        assertEquals(LineLanguage.TUNISIAN, LineLanguages.resolve(AssistantLanguage.ARABIC, ArabicDialect.TUNISIAN, "en"))
        assertEquals(LineLanguage.TUNISIAN, LineLanguages.resolve(AssistantLanguage.ARABIC, ArabicDialect.MAGHREBI, "en"))
        assertEquals(LineLanguage.ARABIC, LineLanguages.resolve(AssistantLanguage.ARABIC, ArabicDialect.MATCH, "en"))
        assertEquals(LineLanguage.ARABIC, LineLanguages.resolve(AssistantLanguage.ARABIC, ArabicDialect.GULF, "fr"))
        assertEquals(LineLanguage.ENGLISH, LineLanguages.resolve(AssistantLanguage.ENGLISH, ArabicDialect.TUNISIAN, "ar"))
        // Following the driver, who has not spoken yet: the language of the screens.
        assertEquals(LineLanguage.TUNISIAN, LineLanguages.resolve(AssistantLanguage.AUTO, ArabicDialect.TUNISIAN, "ar"))
        assertEquals(LineLanguage.FRENCH, LineLanguages.resolve(AssistantLanguage.AUTO, ArabicDialect.MATCH, "fr"))
        assertEquals(LineLanguage.ENGLISH, LineLanguages.resolve(AssistantLanguage.AUTO, ArabicDialect.MATCH, "en"))
        // No column of their own: the English line, said by the assistant in their language.
        listOf(AssistantLanguage.RUSSIAN, AssistantLanguage.POLISH, AssistantLanguage.INDONESIAN).forEach {
            assertEquals(LineLanguage.ENGLISH, LineLanguages.resolve(it, ArabicDialect.MATCH, "ar"))
        }
    }
}
