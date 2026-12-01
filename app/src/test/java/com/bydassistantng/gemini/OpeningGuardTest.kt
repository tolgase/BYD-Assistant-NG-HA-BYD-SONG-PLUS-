package com.bydassistantng.gemini

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Song PLUS 1.7.11: the greeting never sends a command to the car. */
class OpeningGuardTest {
    @Test
    fun beforeTheDriverSpeaksOnlyReadingAndEndingAreAllowed() {
        listOf("read_car", "get_outside_temperature", "get_tyre_pressure", "end_conversation").forEach {
            assertTrue(it, OpeningGuard.allows(it, driverHasSpoken = false))
        }
        listOf("set_window", "run_scene", "set_drive_mode", "navigate_to", "play_media", "speak_outside", "open_app", "remember").forEach {
            assertFalse(it, OpeningGuard.allows(it, driverHasSpoken = false))
        }
    }

    @Test
    fun onceTheDriverHasSpokenTheConversationIsTheirs() {
        assertTrue(OpeningGuard.allows("run_scene", driverHasSpoken = true))
        assertTrue(OpeningGuard.allows("set_window", driverHasSpoken = true))
    }

    @Test
    fun theRefusalSaysNothingWasDone() {
        assertEquals(JsonPrimitive("refused"), OpeningGuard.refusal()["status"])
    }
}
