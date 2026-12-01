package com.bydassistantng.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import com.bydassistantng.util.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val TAG = "PhoneCalls"

/**
 * Song PLUS 1.7.11: whether a phone call is ringing or going on, from every sign Android gives. Pure, unit-tested.
 *
 * A Bluetooth call in the car (the phone paired to the head unit) does not always show in the telephony call state — the
 * head unit has no SIM of its own — so the audio mode and the Bluetooth hands-free profile count as well. Any one of
 * them is enough: the assistant would rather stay quiet for a moment too long than hold the microphone during a call.
 */
object CallSignals {
    // AudioManager.MODE_CALL_SCREENING (Android 11) and MODE_CALL_REDIRECT / MODE_COMMUNICATION_REDIRECT (Android 13),
    // by number so that they are understood on any version.
    private const val MODE_CALL_SCREENING = 4
    private const val MODE_CALL_REDIRECT = 5
    private const val MODE_COMMUNICATION_REDIRECT = 6

    /** Whether the audio mode is one Android only uses while a call rings or goes on. */
    fun modeMeansCall(mode: Int): Boolean = when (mode) {
        AudioManager.MODE_RINGTONE, AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION,
        MODE_CALL_SCREENING, MODE_CALL_REDIRECT, MODE_COMMUNICATION_REDIRECT -> true
        else -> false
    }

    /** Whether the telephony call state (TelephonyManager.CALL_STATE_*) is ringing or off the hook; null = unknown. */
    fun telephonyMeansCall(state: Int?): Boolean =
        state == TelephonyManager.CALL_STATE_RINGING || state == TelephonyManager.CALL_STATE_OFFHOOK

    /**
     * Whether a Bluetooth hands-free call state (BluetoothHeadsetClientCall.CALL_STATE_*) is a live call: active, held,
     * dialling, alerting, incoming or waiting. 7 is "terminated"; null is unknown.
     */
    fun hfpCallStateMeansCall(state: Int?): Boolean = state != null && state in 0..6

    /**
     * The verdict. [ownCommunicationMode] is true while this app itself has put the audio in communication mode, so that
     * its own doing is not taken for a call (it does not, today; kept so that it never can by accident).
     */
    fun inCall(
        audioMode: Int?,
        telephonyState: Int?,
        telecomInCall: Boolean?,
        hfpCallActive: Boolean,
        hfpAudioConnected: Boolean,
        ownCommunicationMode: Boolean = false,
    ): Boolean {
        val mode = audioMode?.let { modeMeansCall(it) && !(ownCommunicationMode && it == AudioManager.MODE_IN_COMMUNICATION) } ?: false
        return mode || telephonyMeansCall(telephonyState) || telecomInCall == true || hfpCallActive || hfpAudioConnected
    }
}

/**
 * Song PLUS 1.7.11: watches for phone calls, so that the assistant never holds the microphone or the speaker during one.
 *
 * The owner's Bluetooth calls in the car once failed with "microphone disabled". Whatever caused that, the assistant must
 * be safe: it does not start listening while a call rings or goes on, and a call that starts during a conversation ends
 * the conversation at once and lets go of the microphone (see [com.bydassistantng.gemini.LiveConversationController]).
 *
 * Read only: nothing here changes a call or the audio. The audio mode is read on demand and, while something is
 * [watch]ed, a few times a second (Android 9 and 10, which the head unit runs, have no listener for it); the Bluetooth
 * hands-free broadcasts and the telephony state are used when Android lets the app see them.
 */
@javax.inject.Singleton
class PhoneCallMonitor @javax.inject.Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: Context,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val audioManager: AudioManager? = context.getSystemService(AudioManager::class.java)

    // What the Bluetooth hands-free profile last said (null until it says something).
    @Volatile private var hfpCallState: Int? = null
    @Volatile private var hfpAudioConnected = false
    @Volatile private var registered = false

    // Whoever is told when a call starts while being watched, and the job that looks.
    private val listeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
    private var watchJob: Job? = null
    @Volatile private var lastInCall = false

    /** True while a call rings or goes on, as far as anything can tell now. Never throws. */
    fun inCall(): Boolean {
        ensureRegistered()
        return try {
            CallSignals.inCall(
                audioMode = runCatching { audioManager?.mode }.getOrNull(),
                telephonyState = telephonyState(),
                telecomInCall = telecomInCall(),
                hfpCallActive = CallSignals.hfpCallStateMeansCall(hfpCallState),
                hfpAudioConnected = hfpAudioConnected,
            )
        } catch (e: Exception) {
            false
        }
    }

    /** Calls [onCall] (once per call) when a call starts, until [stop] is called with the same function. */
    fun watch(onCall: () -> Unit) {
        ensureRegistered()
        listeners.add(onCall)
        synchronized(this) {
            if (watchJob?.isActive == true) return
            lastInCall = inCall()
            watchJob = scope.launch {
                while (isActive) {
                    delay(POLL_MS)
                    check()
                }
            }
        }
    }

    fun stop(onCall: () -> Unit) {
        listeners.remove(onCall)
        synchronized(this) {
            if (listeners.isEmpty()) {
                watchJob?.cancel()
                watchJob = null
            }
        }
    }

    /** Looks now (something hinted at a call: the audio focus was taken, a broadcast came). */
    fun check() {
        val now = inCall()
        val started = now && !lastInCall
        lastInCall = now
        if (started) {
            AppLogger.log(TAG, "A phone call started (audio mode ${runCatching { audioManager?.mode }.getOrNull()})")
            listeners.forEach { runCatching { it() }.onFailure { e -> AppLogger.logError(TAG, "Call listener failed", e) } }
        }
    }

    @SuppressLint("MissingPermission")
    private fun telephonyState(): Int? {
        if (!granted(Manifest.permission.READ_PHONE_STATE)) return null
        return try {
            @Suppress("DEPRECATION")
            context.getSystemService(TelephonyManager::class.java)?.callState
        } catch (e: Exception) {
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun telecomInCall(): Boolean? {
        if (!granted(Manifest.permission.READ_PHONE_STATE)) return null
        return try {
            context.getSystemService(TelecomManager::class.java)?.isInCall
        } catch (e: Exception) {
            null
        }
    }

    private fun granted(permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun ensureRegistered() {
        if (registered) return
        synchronized(this) {
            if (registered) return
            registered = true
        }
        val filter = IntentFilter().apply {
            addAction(ACTION_HFP_CALL_CHANGED)
            addAction(ACTION_HFP_AUDIO_STATE_CHANGED)
            addAction(TelephonyManager.ACTION_PHONE_STATE_CHANGED)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                when (intent?.action) {
                    ACTION_HFP_CALL_CHANGED -> hfpCallState = callStateOf(intent)
                    ACTION_HFP_AUDIO_STATE_CHANGED -> hfpAudioConnected = intent.getIntExtra(EXTRA_STATE, -1) == HFP_AUDIO_CONNECTED
                }
                check()
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(receiver, filter)
            }
        } catch (e: Exception) {
            AppLogger.log(TAG, "Could not listen for call broadcasts: $e")
        }
    }

    /** The state of the call a hands-free broadcast carries (a hidden class, read by reflection), or null. */
    private fun callStateOf(intent: Intent): Int? = try {
        @Suppress("DEPRECATION")
        val call: Any? = intent.getParcelableExtra<android.os.Parcelable>(EXTRA_HFP_CALL)
        call?.javaClass?.getMethod("getState")?.invoke(call) as? Int
    } catch (e: Throwable) {
        null
    }

    companion object {
        /** How often the audio mode is looked at while a conversation (or an offline command) is running. */
        const val POLL_MS = 300L

        // BluetoothHeadsetClient's broadcasts (the car's side of a phone call); public strings of a hidden class.
        const val ACTION_HFP_CALL_CHANGED = "android.bluetooth.headsetclient.profile.action.AG_CALL_CHANGED"
        const val ACTION_HFP_AUDIO_STATE_CHANGED = "android.bluetooth.headsetclient.profile.action.AUDIO_STATE_CHANGED"
        const val EXTRA_HFP_CALL = "android.bluetooth.headsetclient.extra.CALL"
        const val EXTRA_STATE = "android.bluetooth.profile.extra.STATE"
        const val HFP_AUDIO_CONNECTED = 2
    }
}
