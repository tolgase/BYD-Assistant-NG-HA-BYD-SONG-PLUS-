package com.bydassistantng.vehicle

/**
 * Song PLUS edition: the handful of numbers in a car status reading (see [CarStatus.encode]) that the welcome summary
 * and the drive coach use. Read straight out of the JSON text, so this stays pure and unit-tested; a reading the car did
 * not give is null, never zero.
 */
data class StatusFacts(
    val batteryPercent: Double? = null,
    val electricRangeKm: Double? = null,
    val fuelRangeKm: Double? = null,
    val insideCelsius: Double? = null,
    val outsideCelsius: Double? = null,
    val speedKmh: Double? = null,
    val acOn: Boolean? = null,
    val odometerKm: Double? = null,
    /** Where passengers sit ("front passenger", "rear left"…); empty when every reported seat is empty; null when unknown. */
    val passengers: List<String>? = null,
    /**
     * Song PLUS 1.7.10: what is open to the outside, by a name to say aloud ("driver's window", "sunroof"); empty when
     * everything the car reported is shut; null when it reported none of them. Read only, for the greeting.
     */
    val openings: List<String>? = null,
) {
    /** Whether the car said anything at all this time. */
    val hasAny: Boolean
        get() = batteryPercent != null || electricRangeKm != null || fuelRangeKm != null || insideCelsius != null ||
            outsideCelsius != null || speedKmh != null || acOn != null || odometerKm != null || passengers != null ||
            openings != null

    companion object {
        private const val NUMBER = """(-?\d+(?:\.\d+)?(?:[eE][-+]?\d+)?)"""

        fun parse(json: String?): StatusFacts {
            if (json.isNullOrBlank()) return StatusFacts()
            fun num(key: String): Double? =
                Regex("\"" + Regex.escape(key) + "\"\\s*:\\s*" + NUMBER).find(json)?.groupValues?.get(1)?.toDoubleOrNull()
            return StatusFacts(
                batteryPercent = num("battery_percent"),
                electricRangeKm = num("electric_range_km"),
                fuelRangeKm = num("fuel_range_km"),
                insideCelsius = num("cabin_temperature_c"),
                outsideCelsius = num("outside_temperature_c"),
                speedKmh = num("speed_kmh"),
                // The A/C's power is the only "on" in a status reading.
                acOn = Regex("\"on\"\\s*:\\s*(true|false)").find(json)?.groupValues?.get(1)?.toBoolean(),
                odometerKm = odometer(json),
                passengers = passengers(json),
                openings = openings(json),
            )
        }

        /** A window or roof open by less than this (percent) is treated as shut: a margin so a reading of 1 or 2 is not "open" (not a measured value). */
        const val OPEN_PERCENT = 5

        private val WINDOW_NAMES = mapOf(
            "driver" to "driver's window",
            "passenger" to "front passenger window",
            "rear_left" to "rear left window",
            "rear_right" to "rear right window",
        )

        /** The open windows and the sunroof (see [CarStatus]), or null when the car reported none of them. */
        fun openings(json: String): List<String>? {
            val windows = Regex("\"windows_open_percent\"\\s*:\\s*\\{([^}]*)\\}").find(json)?.groupValues?.get(1)
            val read = windows?.let { w ->
                Regex("\"([a-z_]+)\"\\s*:\\s*" + NUMBER).findAll(w).mapNotNull { m -> m.groupValues[2].toDoubleOrNull()?.let { m.groupValues[1] to it } }.toList()
            }.orEmpty()
            val roof = Regex("\"sunroof_open_percent\"\\s*:\\s*" + NUMBER).find(json)?.groupValues?.get(1)?.toDoubleOrNull()
            if (read.isEmpty() && roof == null) return null
            return read.filter { it.second >= OPEN_PERCENT }.map { WINDOW_NAMES[it.first] ?: "${it.first.replace('_', ' ')} window" } +
                listOfNotNull(roof?.takeIf { it >= OPEN_PERCENT }?.let { "sunroof" })
        }

        private val SEAT_NAMES = mapOf(
            "front_passenger" to "front passenger seat",
            "rear_left" to "rear left",
            "rear_middle" to "rear middle",
            "rear_right" to "rear right",
        )

        /** The taken passenger seats, by a name to say aloud; null when the car reported none of the seats. */
        fun passengers(json: String): List<String>? {
            val seats = Regex("\"seats_occupied\"\\s*:\\s*\\{([^}]*)\\}").find(json)?.groupValues?.get(1) ?: return null
            val read = Regex("\"([a-z_]+)\"\\s*:\\s*(true|false)").findAll(seats).map { it.groupValues[1] to (it.groupValues[2] == "true") }.toList()
            if (read.isEmpty()) return null
            return read.filter { it.second }.map { SEAT_NAMES[it.first] ?: it.first.replace('_', ' ') }
        }

        /**
         * The odometer, under whatever name this car's trip computer uses for it (see [TripComputer]): "total_mileage"
         * first, then a name with "odometer"/"odo" in it. Split totals (EV-only, HEV-only kilometres) are not the odometer.
         */
        fun odometer(json: String): Double? {
            val trip = Regex("\"trip_computer\"\\s*:\\s*\\{([^}]*)\\}").find(json)?.groupValues?.get(1) ?: return null
            val entries = Regex("\"([a-z0-9_]+)\"\\s*:\\s*" + NUMBER).findAll(trip)
                .mapNotNull { m -> m.groupValues[2].toDoubleOrNull()?.let { m.groupValues[1] to it } }
                .toList()
            return entries.firstOrNull { it.first == "total_mileage" }?.second
                ?: entries.firstOrNull { (k, _) -> k.contains("odometer") || k.split('_').contains("odo") }?.second
        }
    }
}
