package com.bydassistantng.intercom

import android.content.Context
import android.media.AudioTrack
import android.media.audiofx.LoudnessEnhancer
import android.os.SystemClock
import com.bydassistantng.audio.ExteriorSpeaker
import com.bydassistantng.audio.ExteriorSpeakerSwitch
import com.bydassistantng.phrases.OfflinePhrases
import com.bydassistantng.audio.VoiceSpeaker
import com.bydassistantng.util.AppLogger
import com.bydassistantng.vehicle.ShellHelperVehicleController
import com.bydassistantng.vehicle.StatusFacts
import com.bydassistantng.vehicle.VehicleDispatchResult
import com.bydassistantng.vehicle.VehicleQuery
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "Intercom"

/**
 * Song PLUS 1.7.13: plays a prepared intercom clip named on an [IntercomReceiver] broadcast. By default the clip is
 * heard in the cabin (the existing behaviour); with `outside true` it is played on the cars exterior (AVAS) speaker,
 * reusing the apps own exterior-speaker helper (see [OutsideClipPlayback] for the safeguards).
 */
@Singleton
class IntercomPlayer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val exteriorSpeaker: Optional<ExteriorSpeaker>,
    private val offline: OfflinePhrases,
    private val vehicle: ShellHelperVehicleController,
) {
    private val clips = IntercomClips(File(context.filesDir, "intercom"))

    /** Fetches the clip named by [command] and plays it, in the cabin or outside. Never throws. */
    suspend fun handle(command: IntercomCommand) {
        if (!command.isValid) {
            AppLogger.log(TAG, "Ignored an intercom broadcast with no clip id")
            return
        }
        val pcm = clips.pcm(command.id)
        if (pcm == null) {
            AppLogger.log(TAG, "No prepared clip for id \"${command.id}\" — nothing played")
            return
        }
        try {
            if (command.outside) playOutside(command, pcm) else playCabin(command, pcm)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.logError(TAG, "Intercom playback failed", e)
        }
    }

    private suspend fun playCabin(command: IntercomCommand, pcm: ByteArray) {
        val played = offline.playClip(pcm, VoiceSpeaker.CAR, command.volumePercent)
        AppLogger.log(TAG, "Cabin clip \"${command.id}\" (${command.volumePercent}%): ${if (played) "played" else "not played"}")
    }

    private suspend fun playOutside(command: IntercomCommand, pcm: ByteArray) {
        val sink = CarExteriorClipSink(context, exteriorSpeaker.orElse(null))
        val result = OutsideClipPlayback.run(
            sink = sink,
            parked = readParked(),
            pcm = pcm,
            clipDurationMs = IntercomClips.durationMs(pcm.size),
            volumePercent = command.volumePercent,
        )
        when (result) {
            is OutsideClipResult.Played -> AppLogger.log(TAG, "Outside clip \"${command.id}\" played (${command.volumePercent}%)")
            is OutsideClipResult.Refused -> AppLogger.log(TAG, "Outside clip \"${command.id}\" refused: ${result.reason}")
        }
    }

    /**
     * Whether the car is parked/stationary, by its own status facts: true only when it reported a speed of zero. A
     * reading we could not get, or one the car did not give, is null — treated as "not parked", so the pedestrian
     * warning is never taken over on a guess.
     */
    private suspend fun readParked(): Boolean? = try {
        val note = (vehicle.query(VehicleQuery.CAR_STATUS) as? VehicleDispatchResult.Success)?.note
        val speed = StatusFacts.parse(note).speedKmh ?: return null
        speed <= 0.0
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        AppLogger.log(TAG, "Could not read the car status for the parked check: $e")
        null
    }
}

/**
 * The real [ExteriorClipSink]: the apps own [ExteriorSpeaker]. Open switches the car over (and holds a heartbeat so
 * the helper switches off by itself if the app dies); close puts it back. The clip is made audible outside with the
 * same loudness boost the assistant uses ([LoudnessEnhancer]); the car levels the exterior output itself.
 */
internal class CarExteriorClipSink(
    private val context: Context,
    private val exterior: ExteriorSpeaker?,
) : ExteriorClipSink {
    override val availableOnThisCar: Boolean
        get() = exterior != null && ExteriorSpeakerSwitch.isOnThisCar()

    override suspend fun open(): Boolean = exterior?.open() ?: false

    override suspend fun play(pcm: ByteArray, volumePercent: Int, holdCapMs: Long) = withContext(Dispatchers.IO) {
        val speaker = exterior ?: return@withContext
        val bufferBytes = maxOf(
            pcm.size,
            AudioTrack.getMinBufferSize(IntercomClips.SAMPLE_RATE, android.media.AudioFormat.CHANNEL_OUT_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT),
        )
        val track = speaker.newTrack(IntercomClips.SAMPLE_RATE, bufferBytes)
        val enhancer = runCatching {
            LoudnessEnhancer(track.audioSessionId).apply {
                setTargetGain(boostMbFor(volumePercent))
                enabled = true
            }
        }.getOrNull()
        val deadline = SystemClock.elapsedRealtime() + holdCapMs
        try {
            track.play()
            var offset = 0
            while (offset < pcm.size && SystemClock.elapsedRealtime() < deadline) {
                val chunk = minOf(CHUNK_BYTES, pcm.size - offset)
                val n = track.write(pcm, offset, chunk)
                if (n <= 0) break
                offset += n
            }
            // Let the tail leave the mixer, but never hold the switch past the cap.
            val playMs = IntercomClips.durationMs(pcm.size) + TAIL_MS
            val drainUntil = minOf(SystemClock.elapsedRealtime() + playMs, deadline)
            while (SystemClock.elapsedRealtime() < drainUntil) kotlinx.coroutines.delay(50)
        } finally {
            runCatching { track.stop() }
            runCatching { track.release() }
            runCatching { enhancer?.release() }
        }
    }

    override fun close() {
        exterior?.close()
    }

    private fun boostMbFor(volumePercent: Int): Int {
        val v = volumePercent.coerceIn(IntercomCommand.MIN_VOLUME, IntercomCommand.MAX_VOLUME)
        // 10% -> +30 dB (heard nearby), 100% -> +60 dB (judged loud); the unboosted signal is inaudible a few metres away.
        return (3_000 + (v - IntercomCommand.MIN_VOLUME) * 3_000 / (IntercomCommand.MAX_VOLUME - IntercomCommand.MIN_VOLUME))
    }

    companion object {
        private const val CHUNK_BYTES = 8 * 1024
        private const val TAIL_MS = 400L
    }
}
