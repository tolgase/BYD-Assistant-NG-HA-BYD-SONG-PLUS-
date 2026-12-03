package com.bydassistantng.wake

import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import com.bydassistantng.R
import com.bydassistantng.data.PreferencesRepository
import com.bydassistantng.util.AppLanguage
import com.bydassistantng.util.AppLogger
import com.bydassistantng.util.hasMicPermission
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "WakeWord"
private const val PREFS = "wake_word"
private const val CHUNK_SAMPLES = 1_600 // 100 ms at 16 kHz

// How often the conditions are looked at. A recording that starts in another app also wakes the loop at once.
private const val TICK_MS = 300L
private const val IDLE_TICK_MS = 1_500L

// A conversation the word started is judged once the assistant has been idle again for this long.
private const val WAKE_TURN_SETTLE_MS = 2_500L
private const val HEALTHY_AFTER_MS = 10_000L
private const val STATS_EVERY_MS = 10 * 60_000L

/**
 * Song PLUS 1.8.0: starts the assistant when the driver says its word, instead of pressing the steering-wheel button.
 *
 * Off until switched on in Settings. While it is on and nothing else needs the microphone, a small recording of its own
 * (16 kHz, the plain voice-recognition source) is fed to an on-device keyword detector ([SherpaWakeDetector]); nothing is
 * sent anywhere. When the word is heard the owner is told ([onWake]) and does exactly what a button press does.
 *
 * It lives in the accessibility service, the one part of the app the system keeps alive and lets use the microphone
 * with another app in front. The rules (when to listen, when to give the microphone up, the cooldown, the counters) are
 * in [WakeWordMachine]; this class is the Android around them: the microphone, the detector, the conditions, the sign on
 * screen and the log.
 */
class WakeWordController(
    private val context: Context,
    private val preferences: PreferencesRepository,
    private val assistantBusy: () -> Boolean,
    private val onWake: (phrase: String) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())
    private val audioManager: AudioManager = context.getSystemService(AudioManager::class.java)
    private val powerManager: PowerManager = context.getSystemService(PowerManager::class.java)
    private val store = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val machine = WakeWordMachine()
    private val others = OtherRecorderTracker()
    private val indicator = WakeIndicator(context)
    private val kick = Channel<Unit>(Channel.CONFLATED)
    private val detectorLock = Any()

    private var settings = WakeWordSettings()
    private var tokenizer: WakeTokenizer? = null
    private var detector: WakeDetector? = null
    private var detectorFor: Pair<List<String>, Int>? = null
    @Volatile private var capture: Capture? = null
    private var captureStartedAt = 0L
    private var lastLogged: Pair<WakeState, PauseReason?>? = null
    private var lastStatsAt = 0L
    private var listenedMs = 0L

    // The conversation the word started, until it has been judged: when it was started and whether the assistant took over.
    private var wakeTurnAt = -1L
    private var wakeTurnTookOver = false
    @Volatile private var wakeTurnDriverSpoke = false

    private val recordingCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
            kick.trySend(Unit)
        }
    }

    /** Follows the settings for as long as the service lives. */
    fun start() {
        machine.restore(WakeCounters(store.getInt("detections", 0), store.getInt("false_starts", 0), store.getInt("suppressed", 0)))
        runCatching { audioManager.registerAudioRecordingCallback(recordingCallback, handler) }
        scope.launch {
            preferences.wakeWord.distinctUntilChanged().collectLatest { latest ->
                settings = latest
                if (!latest.enabled) {
                    shutDown()
                    return@collectLatest
                }
                AppLogger.log(TAG, "Wake word on: ${latest.phrases.joinToString(" / ")} (sensitivity ${latest.sensitivity})")
                try {
                    prepareDetector(latest)
                    runLoop()
                } finally {
                    stopCapture("the settings changed or the service stopped")
                }
            }
        }
    }

    fun stop() {
        runCatching { audioManager.unregisterAudioRecordingCallback(recordingCallback) }
        scope.cancel()
        stopCapture("the service stopped")
        indicator.hide()
        synchronized(detectorLock) {
            runCatching { detector?.close() }
            detector = null
        }
    }

    /**
     * Gives the microphone up right now. Called by the service at the very start of a turn (a button press, a greeting),
     * so the conversation's own recording never opens beside this one.
     */
    fun yieldNow() {
        stopCapture("the assistant is starting")
        kick.trySend(Unit)
    }

    /** The assistant understood that somebody spoke in the conversation in progress (it is thinking, acting or answering). */
    fun onDriverSpoke() {
        wakeTurnDriverSpoke = true
    }

    /** Settings: start the counts again. */
    fun resetCounters() {
        machine.resetCounters()
        saveCounters()
        publish()
    }

    // ── The detector ────────────────────────────────────────────────────────────────────────────

    private suspend fun prepareDetector(wanted: WakeWordSettings) {
        val key = wanted.phrases to wanted.sensitivity
        if (detector != null && detectorFor == key) return
        val made = withContext(Dispatchers.Default) {
            try {
                val started = SystemClock.elapsedRealtime()
                val pieces = tokenizer ?: WakeModelFiles.tokenizer(context)?.also { tokenizer = it } ?: return@withContext null
                val model = WakeModelFiles.prepare(context) ?: return@withContext null
                val keywords = WakeModelFiles.writeKeywords(context, pieces, wanted.phrases, wanted.sensitivity) ?: return@withContext null
                SherpaWakeDetector(model, keywords).also {
                    AppLogger.log(TAG, "Detector ready in ${SystemClock.elapsedRealtime() - started} ms: ${keywords.readText().trim().replace("\n", " | ")}")
                }
            } catch (t: Throwable) {
                // UnsatisfiedLinkError included: a unit whose processor the engine was not built for simply has no wake word.
                AppLogger.logError(TAG, "The wake-word detector could not be started", t)
                null
            }
        }
        synchronized(detectorLock) {
            runCatching { detector?.close() }
            detector = made
            detectorFor = if (made != null) key else null
        }
    }

    // ── The loop ────────────────────────────────────────────────────────────────────────────────

    private suspend fun runLoop() {
        while (currentCoroutineContext().isActive) {
            val now = SystemClock.elapsedRealtime()
            step(now)
            val idle = machine.reason == PauseReason.SCREEN_OFF || machine.reason == PauseReason.NO_PERMISSION || machine.reason == PauseReason.ENGINE
            withTimeoutOrNull(if (idle) IDLE_TICK_MS else TICK_MS) { kick.receive() }
        }
    }

    private fun step(now: Long) {
        val running = capture
        if (running != null) {
            if (running.failed) {
                stopCapture("the microphone stopped delivering")
                machine.onCaptureProblem(now, PauseReason.MIC_ERROR)
            } else if (isSilenced(running)) {
                stopCapture("the system is sending silence (another app has the microphone)")
                machine.onCaptureProblem(now, PauseReason.SILENCED)
            } else if (now - captureStartedAt >= HEALTHY_AFTER_MS) {
                machine.onCaptureHealthy()
            }
        }
        val conditions = conditions(now)
        machine.update(now, conditions)
        judgeWakeTurn(now, conditions)
        if (machine.shouldCapture && capture == null) startCapture(now)
        if (!machine.shouldCapture && capture != null) stopCapture(machine.reason?.name ?: machine.state.name)
        logChange()
        if (capture != null && now - lastStatsAt >= STATS_EVERY_MS) logStats(now)
        publish()
    }

    private fun conditions(now: Long): WakeConditions = WakeConditions(
        enabled = settings.enabled,
        micPermission = context.hasMicPermission(),
        engineReady = detector != null,
        screenOn = powerManager.isInteractive,
        inCall = audioManager.mode.let {
            it == AudioManager.MODE_IN_CALL || it == AudioManager.MODE_IN_COMMUNICATION || it == AudioManager.MODE_RINGTONE || it == MODE_CALL_SCREENING
        },
        assistantBusy = assistantBusy(),
        otherAppRecording = others.mustYield(now, otherRecorders()),
    )

    /** The microphone streams that are not this one (other apps, and the assistant's own while it is in a conversation). */
    private fun otherRecorders(): List<RecorderSeen> = try {
        val own = capture?.sessionId
        audioManager.activeRecordingConfigurations
            .filter { it.clientAudioSessionId != own }
            .map { RecorderSeen(it.clientAudioSessionId, it.clientAudioSource) }
    } catch (t: Throwable) {
        emptyList()
    }

    private fun isSilenced(running: Capture): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        return try {
            audioManager.activeRecordingConfigurations.any { it.clientAudioSessionId == running.sessionId && it.isClientSilenced }
        } catch (t: Throwable) {
            false
        }
    }

    // ── The word was heard ──────────────────────────────────────────────────────────────────────

    private fun onHeard(phrase: String) {
        val now = SystemClock.elapsedRealtime()
        // The conditions may have changed since the last look (a button press a moment ago): settle them first.
        machine.update(now, conditions(now))
        val accepted = machine.onDetection(now)
        saveCounters()
        val c = machine.counters
        if (!accepted) {
            AppLogger.log(TAG, "Heard \"$phrase\" but not listening any more (${machine.reason ?: machine.state}) — dropped (suppressed=${c.suppressed})")
            publish()
            return
        }
        stopCapture("the word was heard")
        wakeTurnAt = now
        wakeTurnTookOver = false
        wakeTurnDriverSpoke = false
        AppLogger.log(TAG, "Heard \"$phrase\" — starting the assistant (detections=${c.detections}, false starts=${c.falseStarts}, suppressed=${c.suppressed})")
        publish()
        onWake(phrase)
    }

    /** Once the conversation the word started is over: was anything said in it? If not, it was a false start. */
    private fun judgeWakeTurn(now: Long, c: WakeConditions) {
        if (wakeTurnAt < 0) return
        if (c.assistantBusy) {
            wakeTurnTookOver = true
            return
        }
        if (now - wakeTurnAt < WAKE_TURN_SETTLE_MS) return
        when {
            !wakeTurnTookOver -> AppLogger.log(TAG, "The assistant did not start after the word (see its own lines above) — not counted")
            wakeTurnDriverSpoke -> AppLogger.log(TAG, "Wake turn ended: the driver spoke")
            else -> {
                machine.onWakeTurnEnded(driverSpoke = false)
                saveCounters()
                AppLogger.log(TAG, "Wake turn ended with nothing said: counted as a false start (false starts=${machine.counters.falseStarts} of ${machine.counters.detections} detections)")
            }
        }
        wakeTurnAt = -1L
    }

    // ── The microphone ──────────────────────────────────────────────────────────────────────────

    private fun startCapture(now: Long) {
        val current = detector ?: return
        val record = openRecord()
        if (record == null) {
            machine.onCaptureProblem(now, PauseReason.MIC_ERROR)
            machine.update(now, conditions(now))
            return
        }
        captureStartedAt = now
        lastStatsAt = now
        capture = Capture(record, current)
    }

    private fun openRecord(): AudioRecord? {
        val minBuffer = AudioRecord.getMinBufferSize(SherpaWakeDetector.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) return null
        // A second of room: the detector works in bursts, and a late read must not lose sound.
        val bufferBytes = maxOf(minBuffer * 2, SherpaWakeDetector.SAMPLE_RATE * 2)
        // The plain recognition source first: no call-style processing is switched on in the car for it (the conversation
        // itself uses VOICE_COMMUNICATION for its echo cancelling, which this has no need of).
        for ((source, name) in SOURCES) {
            val record = try {
                AudioRecord(source, SherpaWakeDetector.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferBytes)
            } catch (t: Throwable) {
                AppLogger.log(TAG, "Could not open the $name microphone: $t")
                continue
            }
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                continue
            }
            try {
                record.startRecording()
            } catch (t: Throwable) {
                AppLogger.log(TAG, "Could not start the $name microphone: $t")
                record.release()
                continue
            }
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                runCatching { record.stop() }
                record.release()
                continue
            }
            return record
        }
        AppLogger.log(TAG, "No microphone could be opened for the wake word")
        return null
    }

    private fun stopCapture(why: String) {
        val running = capture ?: return
        capture = null
        listenedMs += SystemClock.elapsedRealtime() - captureStartedAt
        running.stop()
        indicator.hide()
        AppLogger.log(TAG, "Microphone released ($why)")
    }

    /** One recording and the thread that feeds it to the detector. */
    private inner class Capture(private val record: AudioRecord, private val using: WakeDetector) {
        val sessionId: Int = record.audioSessionId
        val gate = EnergyGate()

        @Volatile private var running = true

        @Volatile var failed = false
            private set

        init {
            Thread({ run() }, "WakeWord").apply { isDaemon = true }.start()
        }

        // Still this recording's turn, and the detector it was given is still the one in use (not closed, not replaced).
        private fun live(): Boolean = running && detector === using

        fun stop() {
            running = false
            // Makes a read in progress return, so the thread ends and releases the recording.
            runCatching { record.stop() }
        }

        private fun run() {
            val chunk = ShortArray(CHUNK_SAMPLES)
            try {
                synchronized(detectorLock) { if (live()) using.reset() }
                while (running) {
                    var filled = 0
                    while (filled < chunk.size && running) {
                        val read = record.read(chunk, filled, chunk.size - filled)
                        if (read <= 0) {
                            if (running) {
                                AppLogger.log(TAG, "The microphone returned $read")
                                failed = true
                            }
                            return
                        }
                        filled += read
                    }
                    if (!running) return
                    for (part in gate.offer(chunk.copyOf())) {
                        val samples = FloatArray(part.size) { part[it] / 32768f }
                        val heard = synchronized(detectorLock) { if (live()) using.accept(samples) else null }
                        if (heard != null && running) {
                            handler.post { if (capture === this) onHeard(heard) }
                        }
                    }
                }
            } catch (t: Throwable) {
                AppLogger.logError(TAG, "The wake-word listener stopped on an error", t)
                failed = true
            } finally {
                runCatching { record.stop() }
                record.release()
                kick.trySend(Unit)
            }
        }
    }

    // ── What is shown and logged ────────────────────────────────────────────────────────────────

    private fun shutDown() {
        stopCapture("the wake word was switched off")
        machine.update(SystemClock.elapsedRealtime(), WakeConditions(enabled = false))
        others.clear()
        indicator.hide()
        synchronized(detectorLock) {
            runCatching { detector?.close() }
            detector = null
            detectorFor = null
        }
        logChange()
        publish()
    }

    private fun publish() {
        WakeStatusBus.publish(WakeStatus(machine.state, machine.reason, settings.phrases, machine.counters))
        if (capture != null && machine.state == WakeState.LISTENING) {
            indicator.show(AppLanguage.string(context, R.string.wake_indicator, WakePhrases.display(settings.phrases.first())))
        } else {
            indicator.hide()
        }
    }

    private fun logChange() {
        val now = machine.state to machine.reason
        if (now == lastLogged) return
        lastLogged = now
        AppLogger.log(TAG, "State: ${machine.state}${machine.reason?.let { " ($it)" } ?: ""}")
    }

    private fun logStats(now: Long) {
        lastStatsAt = now
        val gate = capture?.gate ?: return
        val c = machine.counters
        val busy = if (gate.seen > 0) gate.passed * 100 / gate.seen else 0
        AppLogger.log(TAG, "Listening for ${(listenedMs + now - captureStartedAt) / 60_000} min so far; the detector worked on $busy% of the sound; detections=${c.detections}, false starts=${c.falseStarts}, suppressed=${c.suppressed}")
    }

    private fun saveCounters() {
        val c = machine.counters
        store.edit().putInt("detections", c.detections).putInt("false_starts", c.falseStarts).putInt("suppressed", c.suppressed).apply()
    }

    private companion object {
        // AudioManager.MODE_CALL_SCREENING, written out because it only has a name from Android 11.
        const val MODE_CALL_SCREENING = 4

        val SOURCES = listOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION to "VOICE_RECOGNITION",
            MediaRecorder.AudioSource.MIC to "MIC",
        )
    }
}
