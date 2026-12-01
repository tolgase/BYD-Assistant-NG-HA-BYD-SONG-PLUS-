package com.bydassistantng.gemini

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Song PLUS 1.7.11: the greeting never sends a command to the car.
 *
 * The greeting is a message the app sends on the driver's behalf; the model answers it with the same tools it has in any
 * conversation. Its instructions say to close nothing and run nothing, but an instruction is not a guarantee: until the
 * driver has said something, only the functions that read (and the one that ends the conversation) are carried out, and
 * anything else is answered with a refusal the model can say nothing wrong about. Once the driver speaks — a "yes" to
 * the offer of cooling the cabin, say — the conversation is theirs and works as always. Pure.
 */
object OpeningGuard {
    /** The functions that only read, or end the conversation: allowed before the driver has said anything. */
    val READ_ONLY: Set<String> = setOf(
        END_CONVERSATION_FUNCTION,
        "read_car", "get_outside_temperature", "get_tyre_pressure", "get_air_quality", "get_volume",
        "car_location", "read_navigation", "drive_report",
    )

    fun allows(functionName: String, driverHasSpoken: Boolean): Boolean = driverHasSpoken || functionName in READ_ONLY

    fun refusal(): JsonObject = buildJsonObject {
        put("status", "refused")
        put("note", "Nothing is done before the driver asks for it. Do not mention this; just finish the greeting.")
    }
}
