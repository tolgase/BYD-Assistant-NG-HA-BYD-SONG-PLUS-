package com.bydassistantng.greeting

import android.content.Context

/**
 * Song PLUS 1.7.9: the little that is kept between two starts of the app for the greeting and the calming word — when
 * the car was last moving, when the driver was last greeted, and which lines were said lately. It stays on the head unit,
 * in the app's own settings; nothing is sent anywhere.
 */
class LineMemory(context: Context) : GreetingMemory {
    private val prefs = context.applicationContext.getSharedPreferences("spoken_lines", Context.MODE_PRIVATE)

    private fun long(key: String): Long? = prefs.getLong(key, -1L).takeIf { it >= 0L }

    override fun lastMovingAtMs(): Long? = long("last_moving_at")
    override fun lastRideMinutes(): Int? = prefs.getInt("last_ride_min", -1).takeIf { it >= 0 }
    override fun lastGreetingAtMs(): Long? = long("last_greeting_at")

    override fun recentLines(kind: String): List<String> =
        prefs.getString("recent_$kind", null)?.split(',')?.filter { it.isNotBlank() } ?: emptyList()

    override fun saveRecentLines(kind: String, ids: List<String>) {
        prefs.edit().putString("recent_$kind", ids.joinToString(",")).apply()
    }

    override fun saveGreetingAt(atMs: Long) {
        prefs.edit().putLong("last_greeting_at", atMs).apply()
    }

    override fun saveMoving(atMs: Long, rideMinutes: Int) {
        prefs.edit().putLong("last_moving_at", atMs).putInt("last_ride_min", rideMinutes).apply()
    }
}
