package com.bydassistantng.songplus

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.bydassistantng.intercom.IntercomCommand
import com.bydassistantng.intercom.IntercomPlayer
import com.bydassistantng.util.AppLogger
import com.bydassistantng.util.AppUser
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

private const val TAG = "Intercom"

/** How the receiver reaches the apps singletons (it is not created by Hilt). */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface IntercomEntryPoint {
    fun intercomPlayer(): IntercomPlayer
}

/**
 * Song PLUS 1.7.13: plays a prepared clip on command, so the server/agent side can make the car "speak".
 *
 *     am broadcast -n com.bydassistantng.songplus/.IntercomReceiver \
 *         --es id <clipId> --ei vol <10-100> --ez drv <bool> [--ez outside <bool>]
 *
 *  - `id`      (string)  the prepared clip to play (see [com.bydassistantng.intercom.IntercomClips]).
 *  - `vol`     (int)     how loud, 10..100; clamped, a missing one is [IntercomCommand.DEFAULT_VOLUME].
 *  - `drv`     (bool)    whether a cabin clip may be spoken while moving (the existing flag).
 *  - `outside` (bool)    Song PLUS 1.7.13: when true, play on the exterior (AVAS) speaker instead of the cabin.
 *                        Backward-compatible: absent or false behaves exactly as before (cabin).
 *
 * Exterior playback is parked-only, time-capped, and always restores the speaker; if the exterior speaker is not
 * this cars verified feature it is refused (never surprises the owner with indoor audio). See [IntercomPlayer].
 */
class IntercomReceiver : BroadcastReceiver() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onReceive(context: Context, intent: Intent) {
        // The cars second Android user gets broadcasts too, for a copy of the app that must stay idle.
        if (!AppUser.isMain()) {
            AppLogger.log(TAG, "Intercom broadcast as another Android user — ignored")
            return
        }
        val command = IntercomCommand.parse(
            id = intent.getStringExtra(IntercomCommand.EXTRA_ID),
            rawVolume = if (intent.hasExtra(IntercomCommand.EXTRA_VOLUME)) intent.getIntExtra(IntercomCommand.EXTRA_VOLUME, IntercomCommand.DEFAULT_VOLUME) else null,
            duringDrive = intent.getBooleanExtra(IntercomCommand.EXTRA_DURING_DRIVE, false),
            outside = intent.getBooleanExtra(IntercomCommand.EXTRA_OUTSIDE, false),
        )
        AppLogger.log(TAG, "Intercom broadcast: id=\"${command.id}\" vol=${command.volumePercent} drv=${command.duringDrive} outside=${command.outside}")
        val player = try {
            EntryPointAccessors.fromApplication(context.applicationContext, IntercomEntryPoint::class.java).intercomPlayer()
        } catch (e: Exception) {
            AppLogger.logError(TAG, "Could not reach the intercom player", e)
            return
        }
        val pending = goAsync()
        scope.launch {
            try {
                player.handle(command)
            } finally {
                pending.finish()
            }
        }
    }
}
