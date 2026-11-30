package com.bydassistantng.greeting

import com.bydassistantng.audio.VoiceSpeaker
import com.bydassistantng.vehicle.DriverPresence
import com.bydassistantng.vehicle.OutsideTemperatureTool
import com.bydassistantng.vehicle.RawOutsideTemperature
import com.bydassistantng.vehicle.VehicleCommand
import com.bydassistantng.vehicle.VehicleController
import com.bydassistantng.vehicle.VehicleDispatchError
import com.bydassistantng.vehicle.VehicleDispatchResult
import com.bydassistantng.vehicle.VehicleQuery
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The greeting with the chosen opening line, end to end, against a pretend car (nothing here ran on the real one). */
class DynamicGreetingCoordinatorTest {
    private val min = 60_000L
    private val hour = 60 * min

    private class FakeCar(var status: String?, var celsius: Int? = 24) : VehicleController {
        var statusReads = 0
        var temperatureReads = 0

        override suspend fun dispatch(command: VehicleCommand, value: Int): VehicleDispatchResult = error("the greeting must never command the car")

        override suspend fun query(query: VehicleQuery): VehicleDispatchResult = when (query) {
            VehicleQuery.DRIVER_PRESENCE -> VehicleDispatchResult.Success(DriverPresence.encode(DriverPresence.State(DriverPresence.SEAT_OCCUPIED, DriverPresence.DOOR_SHUT)))
            VehicleQuery.OUTSIDE_TEMPERATURE -> {
                temperatureReads++
                celsius?.let { VehicleDispatchResult.Success(OutsideTemperatureTool.encode(RawOutsideTemperature(it, unitCode = 1))) }
                    ?: VehicleDispatchResult.Failure(VehicleDispatchError.HELPER_UNAVAILABLE, "off")
            }
            VehicleQuery.CAR_STATUS -> {
                statusReads++
                status?.let { VehicleDispatchResult.Success(it) } ?: VehicleDispatchResult.Failure(VehicleDispatchError.HELPER_UNAVAILABLE, "off")
            }
            else -> error("unexpected $query")
        }
    }

    private class Host(var result: GreetResult = GreetResult.STARTED) : GreetingHost {
        override val busy = false
        val openings = mutableListOf<String>()
        override suspend fun greet(opening: String, speaker: VoiceSpeaker): GreetResult {
            openings += opening
            return result
        }
    }

    private class Memory : GreetingMemory {
        var moving: Long? = null
        var ride: Int? = null
        var greeted: Long? = null
        val lines = HashMap<String, List<String>>()
        override fun lastMovingAtMs() = moving
        override fun lastRideMinutes() = ride
        override fun lastGreetingAtMs() = greeted
        override fun recentLines(kind: String) = lines[kind] ?: emptyList()
        override fun saveRecentLines(kind: String, ids: List<String>) { lines[kind] = ids }
        override fun saveGreetingAt(atMs: Long) { greeted = atMs }
        override fun saveMoving(atMs: Long, rideMinutes: Int) { moving = atMs; ride = rideMinutes }
    }

    private inner class Rig(val car: FakeCar, val summary: Boolean = false, val language: LineLanguage? = LineLanguage.ENGLISH, val host: Host = Host()) {
        // 08:05 on some day.
        var clock = 20_000L * 24 * hour + 8 * hour + 5 * min
        val memory = Memory()
        val logs = mutableListOf<String>()
        val coordinator = GreetingCoordinator(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            enabled = { true },
            car = car,
            io = Dispatchers.Unconfined,
            host = { host },
            languageToGreetIn = { null },
            notesInUse = { false },
            prepareSession = {},
            discardSession = {},
            speaker = { VoiceSpeaker.CAR },
            now = { clock },
            timeOfDay = { GreetingPrompt.TimeOfDay(8, 5) },
            sleep = { clock += it },
            log = { logs += it },
            summaryWanted = { summary },
            lineLanguage = { language },
            memory = memory,
            dayOfWeek = { 3 },
            zoneOffsetMs = { 0L },
            random = Random(11),
        )

        fun wake(): String {
            val before = host.openings.size
            coordinator.onWake()
            assertEquals(logs.joinToString("\n"), before + 1, host.openings.size)
            return host.openings.last()
        }
    }

    private fun lineIn(prompt: String, pool: List<SpokenLine>, language: LineLanguage = LineLanguage.ENGLISH): SpokenLine? =
        pool.firstOrNull { prompt.contains("«${it.text(language)}»") }

    @Test
    fun theFirstStartOfTheDayOpensWithAMorningLineAndARemarkOnARealReading() {
        val rig = Rig(FakeCar("""{"battery_percent": 96.4, "fuel_range_km": 640, "speed_kmh": 0}"""))
        val prompt = rig.wake()
        assertTrue(prompt, lineIn(prompt, GreetingLines.MORNING) != null)
        // 1.7.10: the clock is not read out.
        assertFalse(prompt, prompt.contains("08:05"))
        // The battery as the car gave it, rounded, in one of the two lines for a full battery.
        assertTrue(prompt, GreetingLines.remarks(GreetingComposer.RemarkKind.BATTERY_FULL).any { prompt.contains("«${it.text(LineLanguage.ENGLISH, 96)}»") })
        assertEquals(rig.clock, rig.memory.greeted)
        assertEquals(2, rig.memory.recentLines(GreetingMemory.GREETING).size)
    }

    @Test
    fun whenTheCarGivesNoReadingsTheGreetingStillComesWithoutAnyNumberOfTheCar() {
        val rig = Rig(FakeCar(status = null, celsius = null))
        val prompt = rig.wake()
        assertTrue(prompt, lineIn(prompt, GreetingLines.MORNING) != null)
        assertFalse(prompt, prompt.contains("percent") || prompt.contains("degrees") || prompt.contains("remark"))
        // 1.7.10: no numbers at all (not even the time).
        assertEquals(prompt, emptyList<String>(), Regex("[0-9]+").findAll(prompt).map { it.value }.toList())
    }

    @Test
    fun anOrdinaryReadingGetsTheTemperatureAsBefore() {
        val rig = Rig(FakeCar("""{"battery_percent": 55, "fuel_range_km": 500}""", celsius = 14))
        val prompt = rig.wake()
        assertTrue(prompt, prompt.contains("14 degrees Celsius outside"))
        assertFalse(prompt, prompt.contains("55"))
    }

    @Test
    fun backAfterAShortStopTheCarIsNotAskedAndOneLineIsSaid() {
        val car = FakeCar("""{"battery_percent": 12}""")
        val rig = Rig(car, summary = true)
        rig.memory.moving = rig.clock - 6 * min
        rig.memory.greeted = rig.clock - 50 * min
        val prompt = rig.wake()
        assertTrue(prompt, prompt.contains("short stop"))
        assertTrue(prompt, lineIn(prompt, GreetingLines.SHORT_STOP) != null)
        assertFalse(prompt, prompt.contains("08:05") || prompt.contains("12"))
        assertEquals(0, car.statusReads)
        assertEquals(0, car.temperatureReads)
    }

    @Test
    fun theWelcomeSummaryKeepsItsNumbersAndGetsTheChosenOpener() {
        val car = FakeCar("""{"battery_percent": 80, "electric_range_km": 95, "fuel_range_km": 600, "cabin_temperature_c": 22}""")
        val rig = Rig(car, summary = true, language = LineLanguage.TUNISIAN)
        val prompt = rig.wake()
        assertTrue(prompt, lineIn(prompt, GreetingLines.MORNING, LineLanguage.TUNISIAN) != null)
        // 1.7.10: an ordinary battery is not read out; only what needs attention is.
        assertFalse(prompt, prompt.contains("80 percent"))
        assertTrue(prompt, prompt.contains("All is well with the car"))
        assertTrue(prompt, prompt.contains("written in Tunisian Arabic (Derja)"))
        // The summary reads the car once; no second reading for a remark.
        assertEquals(1, car.statusReads)
    }

    @Test
    fun dayAfterDayTheOpenerChanges() {
        val rig = Rig(FakeCar("""{"battery_percent": 55}""", celsius = null))
        val said = (1..12).map {
            val line = lineIn(rig.wake(), GreetingLines.MORNING)!!.id
            rig.clock += 24 * hour
            line
        }
        said.zipWithNext().forEach { (a, b) -> assertNotEquals(a, b) }
        said.windowed(4).forEach { assertEquals(4, it.toSet().size) }
    }

    @Test
    fun aGreetingThatCouldNotStartDoesNotUseUpItsLine() {
        val rig = Rig(FakeCar(null, null), host = Host(GreetResult.NO))
        rig.wake()
        assertTrue(rig.memory.recentLines(GreetingMemory.GREETING).isEmpty())
        assertNull(rig.memory.greeted)
    }

    @Test
    fun laterTheSameDayItIsAWelcomeBackOrTheTimeOfDay() {
        val rig = Rig(FakeCar(null, null))
        rig.memory.moving = rig.clock - 2 * hour
        rig.memory.greeted = rig.clock - 3 * hour
        val prompt = rig.wake()
        assertTrue(prompt, lineIn(prompt, GreetingLines.LONG_STOP + GreetingLines.MORNING) != null)
        assertFalse(prompt, prompt.contains("08:05"))
    }

    @Test
    fun withTheLinesOffTheGreetingIsThePlainOne() {
        val rig = Rig(FakeCar(null), language = null)
        val prompt = rig.wake()
        assertTrue(prompt, prompt.contains("a good morning") && prompt.contains("24 degrees Celsius outside"))
        assertFalse(prompt, prompt.contains("«"))
    }

    @Test
    fun anOpenWindowIsMentionedInTheEverydayGreeting() {
        val rig = Rig(FakeCar("""{"battery_percent": 55, "windows_open_percent": {"driver": 60, "passenger": 0}}""", celsius = null))
        val prompt = rig.wake()
        assertTrue(prompt, prompt.contains("the driver's window is open"))
        assertTrue(prompt, prompt.contains("do not close anything"))
    }
}
