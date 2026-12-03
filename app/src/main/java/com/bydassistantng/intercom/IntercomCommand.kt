package com.bydassistantng.intercom

/**
 * Song PLUS 1.7.13: one "speak this clip" command, as it arrives on the [IntercomReceiver] broadcast
 *
 *     am broadcast -n com.bydassistantng.songplus/.IntercomReceiver \
 *         --es id <clipId> --ei vol <10-100> --ez drv <bool> [--ez outside <bool>]
 *
 * The app fetches the prepared clip named [id] and plays it. By default it is heard in the cabin; with
 * [outside] true it is played on the cars exterior (AVAS) speaker instead (see [IntercomPlayer]).
 *
 * Kept pure so it can be unit-tested on its own: the Android receiver only reads the extras and hands them here.
 * The contract is backward-compatible: a broadcast with no `outside` extra (or `outside false`) behaves exactly as
 * before — the clip is played in the cabin.
 */
data class IntercomCommand(
    /** The id of the prepared clip to play. */
    val id: String,
    /** How loud, 10..100 (a percent); out-of-range values are clamped, a missing one becomes [DEFAULT_VOLUME]. */
    val volumePercent: Int,
    /** Whether the cabin clip may be spoken while the car is moving (the existing `drv` flag; ignored when [outside]). */
    val duringDrive: Boolean,
    /** Song PLUS 1.7.13: play on the exterior speaker instead of the cabin. Defaults to false (cabin). */
    val outside: Boolean,
) {
    val isValid: Boolean get() = id.isNotBlank()

    companion object {
        const val COMPONENT = "com.bydassistantng.songplus/.IntercomReceiver"

        /** Extra names on the broadcast. These are the wire contract — do not rename. */
        const val EXTRA_ID = "id"
        const val EXTRA_VOLUME = "vol"
        const val EXTRA_DURING_DRIVE = "drv"
        const val EXTRA_OUTSIDE = "outside"

        const val MIN_VOLUME = 10
        const val MAX_VOLUME = 100
        const val DEFAULT_VOLUME = 70

        /** The volume as the app uses it: clamped into [MIN_VOLUME]..[MAX_VOLUME]. */
        fun clampVolume(raw: Int): Int = raw.coerceIn(MIN_VOLUME, MAX_VOLUME)

        /**
         * Builds a command from the extras as read off the broadcast. [rawVolume] of null means the extra was absent.
         * A blank/absent [id] yields an invalid command the player ignores.
         */
        fun parse(id: String?, rawVolume: Int?, duringDrive: Boolean, outside: Boolean): IntercomCommand =
            IntercomCommand(
                id = id?.trim().orEmpty(),
                volumePercent = clampVolume(rawVolume ?: DEFAULT_VOLUME),
                duringDrive = duringDrive,
                outside = outside,
            )
    }
}
