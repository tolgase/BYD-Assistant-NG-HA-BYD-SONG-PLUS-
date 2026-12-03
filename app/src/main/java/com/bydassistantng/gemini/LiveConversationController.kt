package com.bydassistantng.gemini

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import com.bydassistantng.BuildConfig
import com.bydassistantng.R
import com.bydassistantng.audio.BargeInDetector
import com.bydassistantng.audio.CabinNoise
import com.bydassistantng.cluster.ClusterOptions
import com.bydassistantng.cluster.ClusterScreenAvailability
import com.bydassistantng.audio.DipConfirmer
import com.bydassistantng.audio.Earcon
import com.bydassistantng.audio.Earcons
import com.bydassistantng.audio.EndOfSpeechWait
import com.bydassistantng.audio.HeadrestRoute
import com.bydassistantng.audio.CabinNoiseMonitor
import com.bydassistantng.audio.LivePcmPlayer
import com.bydassistantng.audio.VoiceChannel
import com.bydassistantng.audio.VoiceChannelOptions
import com.bydassistantng.audio.LevelGate
import com.bydassistantng.audio.VoiceSensitivity
import com.bydassistantng.audio.VoiceSpeaker
import com.bydassistantng.audio.LivePcmRecorder
import com.bydassistantng.audio.PhoneCallMonitor
import com.bydassistantng.phrases.OfflinePhrases
import com.bydassistantng.quick.QuickCommands
import com.bydassistantng.drive.DriveMonitor
import com.bydassistantng.drive.RideContext
import com.bydassistantng.drive.RideStyle
import com.bydassistantng.navigation.NavNotifications
import com.bydassistantng.navigation.NavText
import com.bydassistantng.audio.ExteriorVolume
import com.bydassistantng.audio.PlaySoundOutsideTool
import com.bydassistantng.audio.SpeakOutsideTool
import com.bydassistantng.audio.SpeechEndpointer
import com.bydassistantng.audio.UtteranceHold
import com.bydassistantng.audio.pcm16Rms
import com.bydassistantng.data.CoreFeatures
import com.bydassistantng.data.AssistantLanguage
import com.bydassistantng.util.NetworkState
import com.bydassistantng.data.AssistantVoices
import com.bydassistantng.data.ArabicDialect
import com.bydassistantng.data.PreferencesRepository
import com.bydassistantng.memory.AddOutcome
import com.bydassistantng.memory.Exchange
import com.bydassistantng.memory.ForgetMemoryTool
import com.bydassistantng.memory.MemoryContext
import com.bydassistantng.memory.MemoryFact
import com.bydassistantng.memory.MemoryRepository
import com.bydassistantng.memory.RecentExchanges
import com.bydassistantng.memory.RememberTool
import com.bydassistantng.data.SecureCredentials
import com.bydassistantng.util.AppLanguage
import com.bydassistantng.media.PlayMediaTool
import com.bydassistantng.media.PlaybackFollowUp
import com.bydassistantng.util.AppLogger
import com.bydassistantng.vehicle.DriveModeRepeatGuard
import com.bydassistantng.vehicle.DriveModeSwitch
import com.bydassistantng.vehicle.SetDriveModeTool
import com.bydassistantng.vehicle.DEFAULT_IDLE_CLOSE_MS
import com.bydassistantng.vehicle.HEADREST_IDLE_CLOSE_MS
import com.bydassistantng.vehicle.ShellHelperVehicleController
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "LiveConversationController"

/** Why [LiveConversationController.start] gave up, when the caller needs to tell the user something
 * specific rather than quietly trying the classic pipeline. */
enum class StartFailure { NONE, NO_API_KEY, NO_NETWORK, API_KEY_REJECTED, BUSY, OTHER,
    /** Song PLUS 1.7.11: a phone call is ringing or going on; the assistant does not listen during one. */
    PHONE_CALL,
}

// gemini-3.1-flash-live-preview (what this was first built against) is now listed by Google as a
// "legacy, superseded" preview model; gemini-3.8-live went GA on 2026-09-15 and is the documented
// default for low-latency voice agents. Verified against real sessions on the head unit.
private const val MODEL = "gemini-3.8-live"

/** Song PLUS 1.7.11: the same model, for the offline phrase cache's own short sessions (see [com.bydassistantng.phrases.PhraseFetcher]). */
internal const val LIVE_MODEL_NAME = MODEL
private const val SETUP_TIMEOUT_MS = 4_000L

// Upper bound on how long the mic stays open for a single utterance. Without it, a server that never
// detects an end of speech would hold the microphone indefinitely.
private const val MAX_LISTEN_MS = 20_000L

// How long the mic waits for the user to start speaking before the conversation ends by itself — so
// walking away (or just not having anything to say) doesn't leave the assistant listening forever.
private const val NO_SPEECH_TIMEOUT_MS = 12_000L

// How long to wait for *any* server activity once the user has finished. Seen on a head unit: a
// turn with no speech never gets a reply at all (not even a turn-complete), which left the UI on
// "Thinking…" indefinitely. Re-armed on every event, so a long reply that's still streaming never
// trips it.
private const val RESPONSE_TIMEOUT_MS = 12_000L

// After a reply has finished playing, a beat before the "go ahead" chime, so it doesn't land on top of
// the tail of the assistant's own voice.
private const val REOPEN_DELAY_MS = 500L

// Song PLUS 1.7.10 (cut-off fix): ending a conversation flushes the speakers, so it waits this much longer than the
// playback position says. What the app can measure stops at the mixer; the car's amplifier path (stream 17, the
// headrest) adds its own delay after it, and the last word of a goodbye or of the greeting was being flushed in there.
private const val END_TAIL_MS = 400L

// Song PLUS edition: a Wi-Fi dongle in a moving car drops for a second or two and comes straight back. A session
// that broke mid-conversation is retried for this long, waiting between attempts, before the driver is finally told
// the connection was lost — so a brief blip no longer ends the conversation ("cuts and won't resume"). The resumption
// handle is kept across the drop, so the model still knows what was being talked about once the link returns.
private const val RECONNECT_WINDOW_MS = 9_000L
private const val RECONNECT_RETRY_DELAY_MS = 1_200L

// Song PLUS edition: how old the maps app's route and the last look at the seats may be to describe the ride.
private const val NAV_FRESH_MS = 10 * 60_000L
private const val PASSENGERS_FRESH_MS = 3 * 60_000L

// The exterior speaker's helper starts this long after the vehicle helper, not beside it.
private const val HELPER_STAGGER_MS = 1_500L

// How long the start of a conversation waits for the headrest speaker to be switched on before it carries on regardless
// (the voice is then heard where it always was), and how long after a conversation the headrest sound is kept as it is,
// past the last sound, so that a press that follows straight away does not switch it back and forth.
private const val HEADREST_WAIT_MS = 3_000L

// The cabin is listened to for this long, while the connection is being made, so that the volume is right for the first
// tone of the conversation (the monitor that follows each reply starts later), and the start waits at most this long for it.
private const val FIRST_NOISE_MS = 400
private const val FIRST_NOISE_SKIP_MS = 100

// The start never waits for that reading (the microphone can take longer to open than the connection does): at most this
// long past the moment everything else is ready, and then the cabin as it was heard last is used if that was recent.
private const val FIRST_NOISE_WAIT_MS = 150L
private const val NOISE_FRESH_MS = 10 * 60_000L
private const val HEADREST_HOLD_MS = 4_000L

// How often the mic's thread looks at whether music is playing (a call to the audio service), for the level gate.
private const val MUSIC_CHECK_MS = 1_000L

// A session opened ahead of a greeting is not used once it is older than this (the server drops idle sessions).
private const val PREPARED_MAX_MS = 150_000L

// After a conversation the connection to the server is refreshed this often, this many times (about half an hour).
private const val KEEP_WARM_INTERVAL_MS = 4 * 60_000L
private const val KEEP_WARM_REFRESHES = 7

// After a barge-in the user's utterance may turn out to have been nothing (a cough, a bump the detector
// took for speech): the server then never answers, so don't make the user wait the full time to find out.
private const val BARGE_IN_RESPONSE_TIMEOUT_MS = 5_000L

// The first wait after the user finishes a sentence: if the server has not made a sound at all (not even the
// transcript) by now it is not going to. In 313 answered turns the first sign came within 2.2 s at worst, and a
// silent turn used to cost the full 12 s of dead air. Once the server shows signs of life the usual timeout applies.
private const val FIRST_RESPONSE_TIMEOUT_MS = 5_000L

// Consecutive turns the server never answers before the conversation is given up on, rather than
// listening again forever.
private const val MAX_UNANSWERED_TURNS = 2

// After the server refuses a session because of web search, how long before search is tried again.
private const val SEARCH_RETRY_AFTER_MS = 30 * 60_000L

// A barge-in sends the server what was heard just before it was detected, so the first words of the
// interruption aren't lost: 50ms chunks. It has to cover the ~250ms the detector needs to be sure PLUS the
// few hundred ms of the check below, so 16 = 0.8s.
private const val PRE_ROLL_CHUNKS = 16

// When the detector thinks the user is talking over a reply, the reply is first turned down to this
// fraction of its volume and the mic is watched for a moment (see [DipConfirmer]). A sound the speakers
// caused falls with it; the user's voice does not. -18 dB.
private const val DIP_VOLUME = 0.12f

// Song PLUS 1.7.8: the turned-down sound needs the output's own delay to come out of the speakers; until then the mic
// still hears the reply at full volume (which is how the echo "confirmed" itself). 7 chunks = 350 ms are not judged.
private const val DIP_SETTLE_CHUNKS = 7
// ...and a chunk only counts as the user at half the level that tripped the detector or more.
private const val DIP_HOLD_FRACTION = 0.5

// Speaker -> mic delay is ~100-150ms, smeared by the room; the reference window covers it.
// Song PLUS 1.7.8: twice as far back. On the Song PLUS's voice channel the reply is still arriving at the mic well after
// 350 ms, when the reference already read "nothing playing" and the bar fell to its fixed minimum.
private const val REFERENCE_WINDOW_START_MS = 700L
private const val REFERENCE_WINDOW_END_MS = 40L

// Real speech through the processed mic peaks at 5,000+; the "end of speech" the endpointer sometimes
// finds in cabin noise peaks well under 1,000. Anything fainter than this isn't a sentence, so it's
// ignored instead of being sent off and waited on. The level is [VoiceSensitivity.BASE_UTTERANCE_PEAK] moved by
// the voice sensitivity setting: see [minUtterancePeak].

// An interruption spoken while the server is still finishing the reply it was cut off from is held back
// until that reply's turn completes (see [UtteranceHold]). If neither "complete" nor "interrupted" shows up,
// this is the longest to wait.
private const val HOLD_MAX_MS = 5_000L

// Sent after held speech that had already ended, so the server's voice-activity detection hears the pause it
// needs (800ms of 50ms chunks), and the size of one such chunk (50ms of 16kHz mono 16-bit).
private const val SILENCE_TAIL_CHUNKS = 16
private const val SILENCE_CHUNK_BYTES = 1_600

// A server's "interrupted" is followed within moments by the turn-complete of the turn it cut short; that
// one must not be mistaken for the end of the reply that follows.
private const val INTERRUPTED_TURN_COMPLETE_WINDOW_MS = 1_500L

/**
 * Live-API voice conversation: one WebSocket session that lasts the whole conversation, so the model
 * remembers what was said earlier. The mic runs for the whole conversation too, and what happens to its
 * audio depends on the [Gate]:
 *
 *  - [Gate.OPEN] — the user's turn: audio goes to the server, and [SpeechEndpointer] watches for them
 *    to stop.
 *  - [Gate.SILENT] — they've finished: only digital silence goes up, so the server's own voice-activity
 *    detection sees the pause it needs and answers.
 *  - [Gate.BLOCKED] — the assistant is answering: **nothing** goes up. Left open, the car's speakers feed
 *    the reply back into the mic and the server takes that for the user interrupting, cutting the reply
 *    off ~2s in. Instead [BargeInDetector] listens locally and, if the user really does talk over the
 *    reply, cuts it off at once, hands the server what they said (including the half-second before it was
 *    noticed) and goes back to [Gate.OPEN] — a real interruption, not a guess by the server.
 *
 * Then the gate reopens by itself (after the reply has been heard), and the conversation goes on until
 * the user presses the button, says they're done (the model calls `end_conversation`), nobody speaks
 * for [NO_SPEECH_TIMEOUT_MS], or two turns in a row get no reply.
 *
 * [start] itself decides whether Live is even usable: a failed/timed-out setup means the caller should
 * immediately fall back to [ConversationController] for this turn, not retry.
 */
@Singleton
class LiveConversationController @Inject constructor(
    private val liveClient: GeminiLiveClient,
    private val recorder: LivePcmRecorder,
    private val player: LivePcmPlayer,
    private val earcons: Earcons,
    private val vehicleController: ShellHelperVehicleController,
    private val headrestRoute: HeadrestRoute,
    private val secureCredentials: SecureCredentials,
    private val preferencesRepository: PreferencesRepository,
    private val memory: MemoryRepository,
    // Present only in debug builds (see [DriveModeSwitch]).
    driveModes: Optional<DriveModeSwitch>,
    @ApplicationContext private val context: Context,
    // Song PLUS 1.7.11: never the microphone or the speaker during a phone call.
    private val calls: PhoneCallMonitor,
    // Song PLUS 1.7.11: the offline phrase cache, filled from replies that are one of its phrases.
    private val offlinePhrases: OfflinePhrases,
) {
    private val driveModeSwitch: DriveModeSwitch? = driveModes.orElse(null)
    private val driveModeRepeats = DriveModeRepeatGuard()

    // The opt-in car features, as switched in Advanced settings when this conversation started (both off by default).
    private var exteriorSpeakerForSession = false
    private var driveModesForSession = false

    // The instrument cluster (experimental): its switch, and what happens to BYD Maps afterwards.
    private var clusterForSession = ClusterOptions.OFF

    private enum class Gate { OPEN, SILENT, BLOCKED }

    private var vehicleControlEnabledForSession = false
    private var languageForSession = AssistantLanguage.AUTO
    private var dialectForSession = ArabicDialect.MATCH
    private var webSearchForSession = false
    private var voiceForSession: String? = null
    private var searchBlockedUntilMs = 0L

    /** Why the last [start] returned false, and what to tell the user about it (in their language). */
    @Volatile var lastStartFailure = StartFailure.NONE
        private set
    @Volatile var lastStartMessage = ""
        private set
    @Volatile private var bargeInEnabled = CoreFeatures.TALK_OVER_DEFAULT
    private var onStatus: (suspend (TurnStatus) -> Unit)? = null

    // Kept so a session the server dropped between turns can be re-opened transparently.
    private var sessionApiKey: String? = null
    private var sessionInstruction: GeminiContent? = null
    private var sessionTools: List<GeminiTool>? = null

    private var eventJob: Job? = null
    private var listenCapJob: Job? = null
    private var responseWatchdog: Job? = null
    private var doneChimeJob: Job? = null

    /** Waits for the reply to finish playing, then either reopens the gate or ends the conversation. */
    private var nextStepJob: Job? = null

    @Volatile private var conversationActive = false

    /** Song PLUS edition: the server has warned it will close this session; move to a new one at the next break. */
    @Volatile private var goingAway = false

    /** Song PLUS edition: how many times a broken session may be picked up again before the driver is told. */
    private val recovery = SessionRecovery()

    // Set when the model called end_conversation: the conversation ends once its goodbye has played.
    private var endAfterReply = false

    // The assistant opened this conversation itself (the greeting) and its first reply is still to be heard: if that
    // reply does not ask the driver anything the conversation is over once it has played, without the "done" tone
    // (nothing was waited for), which is [quietEnd] until the mic is first opened for the driver.
    private var openingTurn = false
    private var quietEnd = false

    // Whether the log has said, for this conversation, that a late reply was dropped (it would say it for every chunk).
    private var loggedLateReply = false

    // A turn that involves a function call completes twice: once when the model hands over the call,
    // and again after it has spoken the result. Only the second is the end of the exchange.
    private var awaitingSpokenReply = false
    private var unansweredTurns = 0

    // Song PLUS 1.7.8: whether the server has said anything at all in this conversation (see [armResponseWatchdog]).
    private var serverAnsweredInConversation = false

    // Song PLUS 1.7.10 (cut-off fix): when the link dropped in the middle of a spoken answer, the message that asks the
    // model on the new session to finish it; null when there is nothing to finish. Taken by [resumeAfterReply].
    private var pendingContinuation: String? = null

    // Only one "please finish" per answer: a link that drops again during the continuation ends it as before.
    private var continuedThisTurn = false

    // Song PLUS 1.7.11: whether the driver has said anything in this conversation. Until then (the greeting) no command
    // may reach the car: the greeting only ever speaks (see [OpeningGuard]).
    @Volatile private var driverSpoke = false

    // Song PLUS 1.7.11: the audio of the reply being received, kept only while it is short enough to be one of the
    // offline cache's phrases (see [OfflinePhrases.captureFromLive]); null once it is longer, or after a cut-off.
    private var replyAudio: java.io.ByteArrayOutputStream? = java.io.ByteArrayOutputStream()

    // Song PLUS 1.7.11: told when a phone call starts during the conversation.
    private val onPhoneCall: () -> Unit = { scope.launch { endForPhoneCall() } }

    @Volatile private var gate = Gate.BLOCKED

    // How the cabin sounded (dBFS in the speech band) and when, kept for the first tone of the next conversation.
    @Volatile private var lastNoise: Pair<Double, Long>? = null

    // The switch of the car's headrest sound to the headrest speaker for this conversation (see [HeadrestRoute]), while it
    // is being made, and the job that gives it back once the conversation is over and heard.
    private var headrestEngage: Deferred<Boolean>? = null
    private var headrestReleaseJob: Job? = null

    // The cabin noise, listened to while the user's turn and the pauses between turns last (not while the assistant
    // speaks), so each reply on the voice channel starts at a volume that suits the cabin as it is now.
    private val cabinNoise = CabinNoiseMonitor { gate != Gate.BLOCKED }

    // The assistant's memory as this conversation uses it, read when it starts (see [MemoryRepository]).
    private var longTermForSession = false
    private var shortTermForSession = false
    private var factsForSession: List<MemoryFact> = emptyList()
    private var recentForSession: List<Exchange> = emptyList()

    // How many chunks of the user's audio went to the server this turn (for working out why a turn goes unanswered).
    @Volatile private var chunksThisTurn = 0

    // The exchange in progress: what the user said and which functions were called, until its reply is complete.
    private val pendingUser = StringBuilder()
    private val pendingActions = mutableListOf<String>()

    // How long a silence after speech has to last before the turn is over (a setting, read at the start of each conversation).
    @Volatile private var silenceEndMsForSession = EndOfSpeechWait.DEFAULT_MS
    private var endpointer = newEndpointer()
    private val bargeInDetector = BargeInDetector()

    // How firm a sound has to be to count as a sentence for this conversation (see [VoiceSensitivity]).
    @Volatile private var minUtterancePeak = VoiceSensitivity.BASE_UTTERANCE_PEAK

    // Keeps sung words out of what is sent while music plays (see [LevelGate]): whether it is on for this conversation, how
    // many times the background its bar is, and whether music is playing (looked at about once a second, from the mic's thread).
    private val levelGate = LevelGate()
    @Volatile private var levelGateForSession = false
    @Volatile private var levelGateMultiplier = LevelGate.multiplier(VoiceSensitivity.DEFAULT)
    private var musicPlayingNow = false
    private var musicCheckedAtMs = 0L
    private var musicHintForSession = false
    private var identityForSession = com.bydassistantng.data.AssistantIdentity()

    // Between "the detector thinks that's the user" and "it is, cut the reply" / "it isn't, carry on": the
    // reply is turned down and the mic watched. Only touched from the capture thread and the resets below.
    private val dipConfirmer = DipConfirmer(settleChunks = DIP_SETTLE_CHUNKS, holdFraction = DIP_HOLD_FRACTION)
    @Volatile private var dipping = false

    // The last stretch of mic audio while BLOCKED, so a barge-in can include what led up to it. Only
    // ever touched from the mic's capture thread.
    private val preRoll = ArrayDeque<ByteArray>()

    // The user's interruption, kept locally while the server finishes the reply it cut off.
    private val utteranceHold = UtteranceHold()
    private var holdJob: Job? = null

    // Per-reply state used to decide whether a barge-in is possible yet.
    @Volatile private var replyAudioStarted = false
    @Volatile private var turnCompleted = false

    // After the user cuts a reply off locally, whatever of it is still in flight from the server must not
    // start playing again.
    @Volatile private var discardReply = false
    @Volatile private var interruptedAtMs = 0L
    @Volatile private var responseTimeoutMs = RESPONSE_TIMEOUT_MS
    private var lastMicErrorLogMs = 0L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // Output transcripts arrive as incremental fragments, not cumulative text — reporting each one
    // on its own would flicker the UI one word at a time, so they're accumulated per turn.
    private val transcript = StringBuilder()

    private fun newEndpointer() = SpeechEndpointer(silenceEndMs = silenceEndMsForSession)

    /** True while the mic is open for the user to speak. */
    val isListening: Boolean get() = recorder.isRecording && gate == Gate.OPEN

    /** True from the moment a conversation starts until it ends — through listening, thinking and the
     * assistant speaking. This, not [isListening], is what decides whether a button press means "end it"
     * or "start one". */
    val inConversation: Boolean get() = conversationActive

    // Refreshes the pooled connection to the server for a while after a conversation, so a press some minutes
    // later still finds it open (an idle pooled connection is dropped after about five minutes).
    private var keepWarmJob: Job? = null

    private fun keepConnectionWarm() {
        keepWarmJob?.cancel()
        liveClient.preconnect()
        keepWarmJob = scope.launch {
            repeat(KEEP_WARM_REFRESHES) {
                delay(KEEP_WARM_INTERVAL_MS)
                if (!conversationActive) liveClient.preconnect()
            }
        }
    }

    init {
        keepConnectionWarm()
        // A "play X" whose last step could not start anything says so with the error tone.
        PlaybackFollowUp.onNotStarted = { earcons.play(Earcon.ERROR) }
        PlaybackFollowUp.isConversationActive = { conversationActive }
    }

    /** Attempts to open a Live session and start the conversation. Returns false if the session
     * couldn't be established at all (model unavailable, access denied, network error, timeout) —
     * no audio is lost in that case, since capture only starts after setup succeeds, so the caller
     * can fall back to the classic pipeline for this turn with a clean slate.
     *
     * With an [opening] the assistant speaks first: the text is sent to the model as a message and the mic stays closed
     * until the reply is done (the greeting when the driver sits down); without one the user speaks first.
     *
     * A [speaker] given here is where this conversation is heard, in place of the one in the sound settings. */
    suspend fun start(opening: String? = null, speaker: VoiceSpeaker? = null, onStatus: suspend (TurnStatus) -> Unit): Boolean {
        // Before close(), which would otherwise start a press that is waiting for the conversation to end.
        PlaybackFollowUp.cancel()
        keepWarmJob?.cancel()
        // A greeting uses the session that was opened ahead for it, if there is one (waiting for it if it is still being
        // opened); anything else starts afresh and a session kept for a greeting is let go.
        val ahead = if (opening != null) awaitPrepared() else null.also { discardPrepared() }
        close(keepSession = ahead != null)
        // close() deliberately lets queued audio finish, but starting means the user pressed over any
        // previous reply and wants it to stop.
        player.stopAndFlush()
        this.onStatus = onStatus
        transcript.clear()
        endAfterReply = false
        openingTurn = false
        quietEnd = false
        loggedLateReply = false
        awaitingSpokenReply = false
        discardReply = false
        unansweredTurns = 0
        serverAnsweredInConversation = false
        // Song PLUS edition: a new conversation gets the whole recovery budget, and none of the last one's context —
        // a resumption handle kept from an earlier conversation would quietly reopen it instead.
        recovery.reset()
        goingAway = false
        if (ahead == null) liveClient.forgetResumption()

        lastStartFailure = StartFailure.NONE
        lastStartMessage = ""
        // Song PLUS 1.7.11: not while a phone call rings or goes on — the call has the microphone and the speakers.
        if (calls.inCall()) {
            AppLogger.log(TAG, "A phone call is going on — the assistant does not start")
            lastStartFailure = StartFailure.PHONE_CALL
            lastStartMessage = AppLanguage.string(context, R.string.err_phone_call)
            return false
        }
        // Song PLUS 1.7.11: a background fetch of offline phrases gives way to the conversation.
        offlinePhrases.stopPrewarm()
        driverSpoke = opening == null
        replyAudio = java.io.ByteArrayOutputStream()
        val startedAt = SystemClock.elapsedRealtime()
        val apiKey = secureCredentials.getApiKey()
        if (apiKey.isNullOrBlank()) {
            lastStartFailure = StartFailure.NO_API_KEY
            lastStartMessage = AppLanguage.string(context, UserMessages.NO_API_KEY)
            return false
        }

        loadSessionSettings(forGreeting = opening != null)
        bargeInEnabled = preferencesRepository.bargeInEnabled.first()
        val sensitivity = preferencesRepository.voiceSensitivity.first()
        minUtterancePeak = VoiceSensitivity.utterancePeak(sensitivity)
        bargeInDetector.minRms = VoiceSensitivity.bargeInRms(sensitivity)
        levelGateForSession = preferencesRepository.levelGateEnabled.first()
        levelGateMultiplier = LevelGate.multiplier(sensitivity)
        levelGate.reset()
        musicPlayingNow = false
        musicCheckedAtMs = 0L
        if (levelGateForSession) AppLogger.log(TAG, "Level gate on: while music plays, only what is ${"%.1f".format(levelGateMultiplier)} times as loud as the music and cabin is sent")
        if (sensitivity != VoiceSensitivity.DEFAULT) {
            AppLogger.log(TAG, "Voice sensitivity $sensitivity: a sound counts as speech from a peak of $minUtterancePeak, and as talking over the assistant from ${bargeInDetector.minRms}")
        }
        silenceEndMsForSession = EndOfSpeechWait.clamp(preferencesRepository.endOfSpeechWaitMs.first())
        // The voice channel: where and how replies are spoken, for this conversation (off on a car without one).
        player.recoverMusicVolume()
        player.voiceChannel = if (VoiceChannel.isAvailable(context) && preferencesRepository.voiceChannelEnabled.first()) {
            VoiceChannelOptions(
                enabled = true,
                music = preferencesRepository.voiceChannelMusic.first(),
                adaptive = preferencesRepository.voiceChannelAdaptive.first(),
                gainSteps = preferencesRepository.voiceChannelGain.first(),
                dipPercent = preferencesRepository.voiceChannelDip.first(),
                dipAlways = preferencesRepository.voiceChannelDipAlways.first(),
                speaker = speaker ?: preferencesRepository.voiceChannelSpeaker.first(),
            )
        } else {
            VoiceChannelOptions.OFF
        }
        prepareHeadrest()
        val firstNoise: Deferred<Double?>? = if (player.voiceChannel.enabled && player.voiceChannel.adaptive) {
            scope.async(Dispatchers.IO) { CabinNoise.measure(FIRST_NOISE_MS, FIRST_NOISE_SKIP_MS) }
        } else {
            null
        }
        // The tones go the same way as the voice.
        earcons.voiceChannel = player.voiceChannel.enabled
        earcons.speaker = player.voiceChannel.speaker
        // With the headrest as the speaker the tones share the exterior speaker's stream: not while it is on.
        earcons.blocked = { player.voiceChannel.enabled && player.voiceChannel.speaker == VoiceSpeaker.HEADREST && player.exteriorInUse }
        earcons.voiceLevel = { player.voiceBaseVolume }
        pendingUser.clear()
        pendingActions.clear()

        sessionApiKey = apiKey
        buildSession()
        val settingsMs = SystemClock.elapsedRealtime() - startedAt

        val reuse = ahead != null && liveClient.isOpen && ahead.matches(sessionInstruction, sessionTools, voiceForSession, apiKey) &&
            SystemClock.elapsedRealtime() - ahead.at <= PREPARED_MAX_MS
        if (ahead != null) {
            AppLogger.log(
                TAG,
                if (reuse) "Using the session opened ahead (${SystemClock.elapsedRealtime() - ahead.at}ms ago)"
                else "The session opened ahead cannot be used (${ahead.whyNot(liveClient.isOpen, sessionInstruction, sessionTools, voiceForSession, apiKey)}) — opening a new one",
            )
        }
        var opened = reuse || openSession()
        val connectedMs = SystemClock.elapsedRealtime() - startedAt - settingsMs
        // A server that turns the setup down must not leave the user with no assistant at all. The extras are
        // dropped one at a time, search first, so the log says which one it was: "exceeded your current quota"
        // came back for a key that cannot use Google Search while everything else on it worked.
        if (!opened && serverRefusedSetup() && webSearchForSession) {
            AppLogger.log(TAG, "The server refused the session with web search on (${liveClient.lastSetupFailure}) — retrying without it")
            webSearchForSession = false
            buildSession()
            opened = openSession()
            if (opened) {
                searchBlockedUntilMs = SystemClock.elapsedRealtime() + SEARCH_RETRY_AFTER_MS
                AppLogger.log(TAG, "It works without web search, so the server is refusing search for this key (quota or billing?) — skipping it for ${SEARCH_RETRY_AFTER_MS / 60_000} minutes")
            }
        }
        if (!opened && serverRefusedSetup() && voiceForSession != null) {
            AppLogger.log(TAG, "The server refused the session (${liveClient.lastSetupFailure}) — retrying without the custom voice")
            voiceForSession = null
            buildSession()
            opened = openSession()
        }
        if (!opened) {
            AppLogger.log(TAG, "Live session unavailable — caller should fall back to the classic pipeline")
            recordStartFailure()
            liveClient.close()
            scheduleHeadrestRelease()
            return false
        }

        // Song PLUS 1.7.11: a call may have started while the session was being opened.
        if (calls.inCall()) {
            AppLogger.log(TAG, "A phone call started while connecting — the assistant does not start")
            lastStartFailure = StartFailure.PHONE_CALL
            lastStartMessage = AppLanguage.string(context, R.string.err_phone_call)
            close()
            return false
        }
        if (!recorder.start(onChunk = ::onMicChunk)) {
            AppLogger.logError(TAG, "Live session ready but mic capture failed to start")
            close()
            return false
        }
        calls.watch(onPhoneCall)
        // Song PLUS edition: the driver's first phrase is also heard offline, so a car command is done at once.
        if (vehicleControlEnabledForSession && opening == null) QuickCommands.beginTap(context, vehicleController)
        awaitHeadrest()
        // The volume before the first tone, not after it: the tone is on the same stream as the voice.
        settleVolume(firstNoise)
        // Active before the greeting's words are sent, so that the reply to them is not taken for a late one.
        conversationActive = true
        if (opening == null) openGate() else beginOpening(opening)
        if (player.voiceChannel.enabled && player.voiceChannel.adaptive) {
            player.cabinNoise = { cabinNoise.estimate() }
            cabinNoise.start()
        }
        // The music is dealt with from here to the end of the conversation, not only while the assistant speaks.
        player.beginConversationMusic()
        AppLogger.log(
            TAG,
            "Ready to listen ${SystemClock.elapsedRealtime() - startedAt}ms after start " +
                "(settings ${settingsMs}ms, connection and setup ${connectedMs}ms)",
        )
        // The vehicle helper is started now, while the user is still speaking, so the first command does not wait
        // for it to boot — but only once the connection is up: two JVMs starting at the same moment as the
        // connection's TLS handshake and setup were competing with it for the head unit's CPU. The exterior
        // speaker's helper follows the vehicle helper rather than starting beside it.
        if (vehicleControlEnabledForSession) warmUpHelpers()
        return true
    }

    /**
     * What the server session is built from, read from the settings and the memory: the same for [prepare] and [start].
     * A session for a greeting carries the remembered notes but not the last exchanges: those age out minute by minute, so
     * a session opened ahead would no longer match the one built when the greeting starts, and could not be used.
     */
    private suspend fun loadSessionSettings(forGreeting: Boolean) {
        languageForSession = preferencesRepository.assistantLanguage.first()
        identityForSession = preferencesRepository.identity.first()
        AppLogger.log(TAG, "Reply language: $languageForSession")
        vehicleControlEnabledForSession = preferencesRepository.vehicleControlEnabled.first()
        dialectForSession = preferencesRepository.arabicDialect.first()
        // Off while a recent session showed the server refusing it (see [searchBlockedUntilMs]).
        webSearchForSession = preferencesRepository.webSearchEnabled.first() && SystemClock.elapsedRealtime() >= searchBlockedUntilMs
        voiceForSession = AssistantVoices.valid(preferencesRepository.assistantVoice.first()) ?: AssistantVoices.DEFAULT
        longTermForSession = preferencesRepository.longTermMemoryEnabled.first()
        shortTermForSession = preferencesRepository.shortTermMemoryEnabled.first()
        exteriorSpeakerForSession = preferencesRepository.exteriorSpeakerEnabled.first()
        driveModesForSession = preferencesRepository.driveModesEnabled.first()
        clusterForSession = ClusterOptions(
            enabled = ClusterScreenAvailability.isOnThisCar(context) && preferencesRepository.clusterScreenEnabled.first(),
            keepMapsDisabled = preferencesRepository.clusterKeepMapsDisabled.first(),
        )
        musicHintForSession = preferencesRepository.musicHintEnabled.first()
        // Song PLUS edition: the ride as it stands, for the assistant's hidden manners (see [RideStyle]). Not for an opening the
        // assistant speaks itself (the greeting, a drive tip): its session may have been opened ahead and must still match.
        rideForSession = if (forGreeting) null else currentRide()
        rideForSession?.let { AppLogger.log(TAG, "Ride: ${RideStyle.mode(it)} ($it)") }
        factsForSession = if (longTermForSession) memory.currentFacts() else emptyList()
        recentForSession = if (shortTermForSession && !forGreeting) memory.recentExchanges() else emptyList()
        if (factsForSession.isNotEmpty() || recentForSession.isNotEmpty()) {
            AppLogger.log(TAG, "Memory: ${factsForSession.size} remembered fact(s), ${recentForSession.size} recent exchange(s) carried in")
        }
    }

    private var rideForSession: RideContext? = null

    /** Minutes on the road (the drive monitor), minutes to go (the maps app's navigation), and who is on board. */
    private fun currentRide(): RideContext {
        val now = SystemClock.elapsedRealtime()
        val nav = NavNotifications.latest?.takeIf { now - it.atMs <= NAV_FRESH_MS }
        val seen = DriveMonitor.latest?.takeIf { System.currentTimeMillis() - it.atMs <= PASSENGERS_FRESH_MS }
        return RideContext(
            rideMinutes = DriveMonitor.ride.minutes(System.currentTimeMillis()),
            minutesToGo = nav?.let { NavText.parse(it.lines).minutesLeft },
            passengers = seen?.facts?.passengers,
        )
    }

    /** A server session opened ahead of a greeting, and what it was built from (it is only used if that still holds). */
    private class Prepared(
        val instruction: GeminiContent?,
        val tools: List<GeminiTool>?,
        val voice: String?,
        val apiKey: String,
        val at: Long,
    ) {
        fun matches(instruction: GeminiContent?, tools: List<GeminiTool>?, voice: String?, apiKey: String) =
            this.instruction == instruction && this.tools == tools && this.voice == voice && this.apiKey == apiKey

        /** For the log: what stops this session being used, or null if nothing does. */
        fun whyNot(open: Boolean, instruction: GeminiContent?, tools: List<GeminiTool>?, voice: String?, apiKey: String): String? = when {
            !open -> "the server closed it"
            SystemClock.elapsedRealtime() - at > PREPARED_MAX_MS -> "it is too old"
            this.apiKey != apiKey -> "the key changed"
            this.instruction != instruction -> "the instructions changed"
            this.tools != tools -> "the tools changed"
            this.voice != voice -> "the voice changed"
            else -> null
        }
    }

    @Volatile private var prepared: Prepared? = null
    @Volatile private var prepareJob: Job? = null

    /**
     * Opens the server session now, for a greeting that is about to open the conversation itself: connecting and setting
     * up takes most of a second, which is better spent while the driver is still getting in than after they are seated.
     * Nothing else is touched (no microphone, no speakers, no headrest): [start] with an opening takes the session over,
     * and [discardPrepared] lets it go if the greeting does not happen. Returns once the session is open or has failed.
     */
    suspend fun prepare() {
        if (conversationActive || prepared != null) return
        prepareJob?.let { if (it.isActive) return it.join() }
        val job = scope.launch { prepareNow() }
        prepareJob = job
        job.join()
    }

    private suspend fun prepareNow() {
        val apiKey = secureCredentials.getApiKey()
        if (apiKey.isNullOrBlank()) return
        val startedAt = SystemClock.elapsedRealtime()
        loadSessionSettings(forGreeting = true)
        sessionApiKey = apiKey
        buildSession()
        // No conversation yet: whatever the session says before one starts is for nobody.
        onStatus = null
        if (!openSession()) {
            AppLogger.log(TAG, "Could not open the session ahead (${liveClient.lastSetupFailure}) — the greeting will open one when it starts")
            eventJob?.cancel()
            eventJob = null
            liveClient.close()
            return
        }
        prepared = Prepared(sessionInstruction, sessionTools, voiceForSession, apiKey, SystemClock.elapsedRealtime())
        AppLogger.log(TAG, "Opened the session ahead of the greeting in ${SystemClock.elapsedRealtime() - startedAt}ms")
    }

    /** The session opened ahead, once it is open (waits while it is being opened), or null if there is none. */
    private suspend fun awaitPrepared(): Prepared? {
        prepareJob?.join()
        prepareJob = null
        return prepared.also { prepared = null }
    }

    /** Lets go of a session opened ahead that is not going to be used. Does nothing once a conversation has begun. */
    fun discardPrepared() {
        val opening = prepareJob?.isActive == true
        prepareJob?.cancel()
        prepareJob = null
        // Nothing to let go of, or a conversation has the session now.
        if ((prepared == null && !opening) || conversationActive) return
        AppLogger.log(TAG, "The session opened ahead is not needed — closing it")
        prepared = null
        eventJob?.cancel()
        eventJob = null
        liveClient.close()
    }

    /**
     * Starts putting the car's headrest sound on the headrest speaker if that is where the voice is to be heard, while
     * the connection is being made; otherwise gives back what an earlier conversation left switched (the user may have
     * chosen the car's speakers since, or it was cut short).
     */
    private fun prepareHeadrest() {
        headrestReleaseJob?.cancel()
        headrestReleaseJob = null
        headrestEngage = null
        vehicleController.idleCloseMs = if (player.voiceChannel.enabled && player.voiceChannel.speaker == VoiceSpeaker.HEADREST) {
            HEADREST_IDLE_CLOSE_MS
        } else {
            DEFAULT_IDLE_CLOSE_MS
        }
        if (player.voiceChannel.enabled && player.voiceChannel.speaker == VoiceSpeaker.HEADREST) {
            headrestEngage = scope.async { headrestRoute.engage() }
        } else if (headrestRoute.hasPending) {
            scope.launch { headrestRoute.release() }
        }
    }

    /** Before the first sound (the listening tone): waits, for a short while at most, for the headrest speaker to be switched on. */
    private suspend fun awaitHeadrest() {
        val engaging = headrestEngage ?: return
        val engaged = withTimeoutOrNull(HEADREST_WAIT_MS) { engaging.await() }
        if (engaged != true) AppLogger.log(TAG, "The headrest speaker is not on (${if (engaged == null) "too slow" else "not available"}) — the voice is heard in the car")
    }

    /**
     * Sets the volume for the cabin before the first tone, so it is not at a level left over from earlier. The cabin was
     * listened to while the connection opened (see [FIRST_NOISE_MS]); if that reading is not there by now it is not
     * waited for, and what the cabin sounded like at the end of the last conversation stands in if that was recent.
     */
    private suspend fun settleVolume(firstNoise: Deferred<Double?>?) {
        if (!player.voiceChannel.enabled) return
        val read = firstNoise?.let { withTimeoutOrNull(FIRST_NOISE_WAIT_MS) { it.await() } }
        // Heard with the music at its usual level, which the conversation is about to turn down: read as the cabin will sound.
        val allowance = if (read != null) player.musicAllowanceDb() else 0.0
        val measured = read?.minus(allowance)
        if (allowance > 0.0) {
            AppLogger.log(TAG, "Music is playing: the cabin reading of ${"%.1f".format(read)} dBFS counts as ${"%.1f".format(measured)} (the music is about to be turned down)")
        }
        if (measured != null) lastNoise = measured to SystemClock.elapsedRealtime()
        val recent = lastNoise?.takeIf { SystemClock.elapsedRealtime() - it.second <= NOISE_FRESH_MS }?.first
        val noise = measured ?: recent
        player.adaptVolume(noise = noise, quiet = noise == null && firstNoise != null)
        // The reading that was not ready is kept for the next conversation, and the monitor has its own by the first reply.
        if (measured == null && firstNoise != null) {
            scope.launch { firstNoise.await()?.let { lastNoise = it to SystemClock.elapsedRealtime() } }
        }
    }

    /** The conversation is over: once its last sound has been heard, the headrest sound goes back as it was. */
    private fun scheduleHeadrestRelease() {
        if (headrestEngage == null && !headrestRoute.hasPending) return
        headrestEngage = null
        headrestReleaseJob?.cancel()
        headrestReleaseJob = scope.launch {
            delay(player.remainingPlaybackMs() + HEADREST_HOLD_MS)
            headrestRoute.release()
        }
    }

    private fun warmUpHelpers() {
        vehicleController.warmUp()
        // Nothing for the exterior speaker is started unless it is switched on.
        if (exteriorSpeakerForSession) {
            scope.launch {
                delay(HELPER_STAGGER_MS)
                player.prepareOutside()
            }
        }
    }

    /** The tools and instructions for this session, from the settings read at [start]. */
    private fun buildSession() {
        sessionTools = assistantTools(
            vehicleControlEnabledForSession,
            conversation = true,
            webSearch = webSearchForSession,
            exteriorSpeaker = player.canSpeakOutside && exteriorSpeakerForSession,
            soundEffects = if (exteriorSpeakerForSession) player.soundEffects else emptyList(),
            memoryTools = longTermForSession,
            driveModes = driveModeSwitch != null && driveModesForSession,
            clusterScreen = clusterForSession.enabled,
        )
        sessionInstruction = GeminiContent(
            parts = listOf(
                GeminiPart(
                    text = voiceAssistantSystemPrompt(
                        languageForSession,
                        conversation = true,
                        dialect = dialectForSession,
                        webSearch = webSearchForSession,
                        memory = MemoryContext(tools = longTermForSession, facts = factsForSession, recent = recentForSession),
                        musicHint = musicHintForSession,
                        identity = identityForSession,
                        ride = rideForSession,
                    ),
                ),
            ),
        )
    }

    /** True when the server itself turned the setup down (for whatever reason: unsupported option, quota, key),
     * as opposed to the network being down or nothing coming back at all. */
    private fun serverRefusedSetup(): Boolean =
        !liveClient.lastSetupTimedOut && liveClient.lastSetupFailure.let { it != null && it != FailureKind.NO_NETWORK }

    /** Works out, from how the setup failed, what the user should be told. */
    private fun recordStartFailure() {
        val kind = liveClient.lastSetupFailure
        val offline = kind == FailureKind.NO_NETWORK || (liveClient.lastSetupTimedOut && !NetworkState.isOnline(context))
        when {
            offline -> {
                lastStartFailure = StartFailure.NO_NETWORK
                lastStartMessage = UserMessages.text(context, FailureKind.NO_NETWORK)
            }
            kind == FailureKind.API_KEY_REJECTED -> {
                lastStartFailure = StartFailure.API_KEY_REJECTED
                lastStartMessage = UserMessages.text(context, kind)
            }
            kind == FailureKind.BUSY -> {
                lastStartFailure = StartFailure.BUSY
                lastStartMessage = UserMessages.text(context, kind)
            }
            else -> {
                lastStartFailure = StartFailure.OTHER
                lastStartMessage = UserMessages.text(context, FailureKind.OTHER)
            }
        }
        AppLogger.log(TAG, "Start failure: $lastStartFailure (setup=$kind, timedOut=${liveClient.lastSetupTimedOut})")
    }

    /** Opens (or re-opens) the WebSocket and starts listening to its events. */
    private suspend fun openSession(resume: Boolean = false): Boolean {
        val apiKey = sessionApiKey ?: return false
        val ready = liveClient.connectAndSetup(
            apiKey, MODEL, sessionInstruction ?: return false, sessionTools, voiceForSession, SETUP_TIMEOUT_MS,
            resume = resume && liveClient.canResume,
        )
        if (!ready) return false
        eventJob?.cancel()
        // Song PLUS 1.7.10: UNDISPATCHED, so the collector is subscribed before this returns. Launched normally, it
        // subscribed a moment later, and anything the server sent in between (the first chunk of a greeting or of a
        // continuation sent right after this) went to no subscriber and was lost.
        eventJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            liveClient.eventFlow.collect { event ->
                // One bad event must not kill the process: an uncaught exception in here used to crash the app.
                try {
                    handleEvent(event)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    AppLogger.logError(TAG, "Error handling $event", e)
                }
            }
        }
        return true
    }

    /** The user's turn begins: the mic's audio goes to the server, with fresh end-of-speech detection, the
     * "go ahead" tone, and the timers that stop a silent or endless utterance. */
    private fun openGate() {
        endpointer = newEndpointer()
        continuedThisTurn = false
        pendingContinuation = null
        awaitingSpokenReply = false
        replyAudioStarted = false
        turnCompleted = false
        discardReply = false
        chunksThisTurn = 0
        endDip()
        responseTimeoutMs = RESPONSE_TIMEOUT_MS
        holdJob?.cancel()
        utteranceHold.discard()
        synchronized(preRoll) { preRoll.clear() }
        quietEnd = false
        levelGate.beginTurn()
        replyAudio = java.io.ByteArrayOutputStream()
        // The driver's turn: whatever reply there was is over (also when its turn-complete never came).
        player.replyTurnOpen = false
        gate = Gate.OPEN
        earcons.play(Earcon.LISTENING)
        armListenTimeouts(afterBargeIn = false)
    }

    /**
     * The assistant's turn begins, before the user has said anything: [text] goes to the model as a message, and the mic
     * stays closed (as it is while any reply is spoken) until the reply is done, when [resumeAfterReply] opens it as
     * after any other reply. No "go ahead" tone: nothing is being waited for yet.
     */
    private fun beginOpening(text: String) {
        endpointer = newEndpointer()
        awaitingSpokenReply = false
        replyAudioStarted = false
        turnCompleted = false
        discardReply = false
        chunksThisTurn = 0
        endDip()
        responseTimeoutMs = RESPONSE_TIMEOUT_MS
        holdJob?.cancel()
        utteranceHold.discard()
        synchronized(preRoll) { preRoll.clear() }
        gate = Gate.BLOCKED
        openingTurn = true
        quietEnd = true
        AppLogger.log(TAG, "Opening the conversation: the assistant speaks first")
        liveClient.sendText(text)
        scope.launch { onStatus?.invoke(TurnStatus.Thinking) }
        armResponseWatchdog(firstWait = true)
    }

    /**
     * Song PLUS 1.7.10 (cut-off fix): the link dropped while the assistant was answering, and a new session is open. The
     * model is asked to finish the answer from where the driver stopped hearing it, instead of the mic simply reopening
     * on half an answer. The mic stays closed, as for any reply; whether this was the greeting is left as it was.
     */
    private fun beginContinuation(text: String) {
        endpointer = newEndpointer()
        awaitingSpokenReply = false
        replyAudioStarted = false
        turnCompleted = false
        discardReply = false
        chunksThisTurn = 0
        endDip()
        responseTimeoutMs = RESPONSE_TIMEOUT_MS
        holdJob?.cancel()
        utteranceHold.discard()
        synchronized(preRoll) { preRoll.clear() }
        gate = Gate.BLOCKED
        AppLogger.log(TAG, "Asking the model to finish the answer the dropped link cut off")
        liveClient.sendText(text)
        armResponseWatchdog(firstWait = true)
    }

    /** Whether a sentence (not just cabin noise, which the filter below ignores) has been heard this turn. */
    private fun heardRealSpeech(): Boolean =
        endpointer.speechDetected && (!recorder.usesVoiceProcessing || endpointer.peak >= minUtterancePeak)

    private fun armListenTimeouts(afterBargeIn: Boolean) {
        listenCapJob?.cancel()
        listenCapJob = scope.launch {
            if (!afterBargeIn) {
                delay(NO_SPEECH_TIMEOUT_MS)
                // Only reached while nothing has answered yet: once the server replies the gate closes and
                // this job is cancelled.
                if (isListening && !heardRealSpeech()) {
                    AppLogger.log(TAG, "Nobody spoke for ${NO_SPEECH_TIMEOUT_MS}ms — ending the conversation")
                    endConversation()
                    return@launch
                }
                delay(MAX_LISTEN_MS - NO_SPEECH_TIMEOUT_MS)
            } else {
                delay(MAX_LISTEN_MS)
            }
            if (isListening) {
                if (!heardRealSpeech()) {
                    // Only ever faint sounds in all that time (each one was ignored): there is nothing to send.
                    AppLogger.log(TAG, "Only faint sounds for ${MAX_LISTEN_MS}ms — ending the conversation")
                    endConversation()
                } else {
                    AppLogger.log(TAG, "No end of turn after ${MAX_LISTEN_MS}ms — closing the mic")
                    stopListening()
                }
            }
        }
    }

    /** Whether the level gate is working now: it is on for this conversation and music is playing (looked at about once a second). */
    private fun levelGateActive(): Boolean {
        if (!levelGateForSession) return false
        val now = SystemClock.elapsedRealtime()
        if (now - musicCheckedAtMs >= MUSIC_CHECK_MS) {
            musicCheckedAtMs = now
            val playing = player.musicIsPlaying()
            if (playing != musicPlayingNow) {
                musicPlayingNow = playing
                AppLogger.log(TAG, if (playing) "Music is playing: the level gate is working" else "No music is playing: the level gate is idle")
                levelGate.beginTurn()
            }
        }
        return musicPlayingNow
    }

    /** For the log: what the level gate did this turn, or nothing when it was idle. */
    private fun levelGateNote(): String =
        if (levelGateForSession && musicPlayingNow && levelGate.chunksSeen > 0) {
            ", level gate silenced ${levelGate.chunksSilenced} of ${levelGate.chunksSeen} (bar ${levelGate.bar} over a background of ${levelGate.backgroundLevel})"
        } else {
            ""
        }

    /** Called ~every 50ms from the mic's capture thread, whatever the gate. */
    private fun onMicChunk(chunk: ByteArray) {
        QuickCommands.onLiveChunk(chunk)
        try {
            handleMicChunk(chunk)
        } catch (e: Throwable) {
            // Called 20 times a second on the capture thread, where an uncaught exception kills the app.
            val now = SystemClock.elapsedRealtime()
            if (now - lastMicErrorLogMs > 5_000) {
                lastMicErrorLogMs = now
                AppLogger.logError(TAG, "Error handling a mic chunk", e)
            }
        }
    }

    private fun handleMicChunk(chunk: ByteArray) {
        when (gate) {
            Gate.OPEN -> {
                bargeInDetector.observeAmbient(pcm16Rms(chunk))
                // While music plays (and the setting is on) only what is clearly louder than the music goes to the server; the
                // rest goes as silence, a few chunks late (see [LevelGate]).
                val outgoing = if (levelGateActive()) levelGate.process(chunk, pcm16Rms(chunk), levelGateMultiplier) else chunk
                if (outgoing != null && !utteranceHold.offer(outgoing)) {
                    liveClient.sendAudioChunk(outgoing)
                    chunksThisTurn++
                }
                if (endpointer.onChunk(pcm16Rms(chunk))) {
                    if (recorder.usesVoiceProcessing && endpointer.peak < minUtterancePeak) {
                        // Cabin noise, not a sentence: keep listening rather than sending it off and
                        // waiting up to 12s for an answer that will never come.
                        AppLogger.log(TAG, "Ignored a faint sound (${endpointer.summary()})")
                        endpointer = newEndpointer()
                    } else {
                        scope.launch {
                            if (isListening) {
                                AppLogger.log(TAG, "User stopped speaking — ending the turn (${endpointer.summary()}, sent $chunksThisTurn audio chunks${levelGateNote()})")
                                VehicleFunctionDispatcher.newUserTurn()
                                stopListening()
                            }
                        }
                    }
                }
            }
            Gate.SILENT -> {
                bargeInDetector.observeAmbient(pcm16Rms(chunk))
                // While an interruption is held back the silence tail is added when it is released.
                if (!utteranceHold.isHolding) liveClient.sendAudioChunk(ByteArray(chunk.size))
            }
            Gate.BLOCKED -> {
                synchronized(preRoll) {
                    preRoll.addLast(chunk)
                    while (preRoll.size > PRE_ROLL_CHUNKS) preRoll.removeFirst()
                }
                if (dipping) {
                    checkDip(pcm16Rms(chunk))
                } else if (bargeInEnabled && recorder.usesVoiceProcessing && bargeInPossible()) {
                    val now = SystemClock.elapsedRealtime()
                    val reference = player.referenceRms(now - REFERENCE_WINDOW_START_MS, now - REFERENCE_WINDOW_END_MS)
                    val micRms = pcm16Rms(chunk)
                    if (bargeInDetector.onChunk(micRms, reference)) beginDip(micRms)
                }
            }
        }
    }

    /** Talking over the assistant only makes sense once there is a reply to talk over (or one has just
     * ended): while it is still working on a function call there is nothing to interrupt. */
    // Not while the exterior speaker is playing: the cabin does not hear that as a reply, and it is loud enough
    // to reach the mic, where it was taken for the user talking over the assistant and cut the announcement off.
    private fun bargeInPossible(): Boolean = (replyAudioStarted || turnCompleted) && !player.exteriorSoundActive

    /** The detector thinks the user is talking over the reply. Don't cut it yet: turn it right down and see
     * whether the mic stays loud (the user) or falls away (a burst of noise, the speakers' own echo). */
    private fun beginDip(triggerRms: Int) {
        AppLogger.log(TAG, "Possible barge-in — turning the reply down to check (${bargeInDetector.summary()})")
        dipConfirmer.begin(triggerRms)
        dipping = true
        player.setVolume(DIP_VOLUME)
    }

    private fun checkDip(micRms: Int) {
        when (dipConfirmer.onChunk(micRms)) {
            DipConfirmer.Verdict.PENDING -> Unit
            DipConfirmer.Verdict.CONFIRMED -> bargeIn()
            DipConfirmer.Verdict.REJECTED -> {
                AppLogger.log(TAG, "Not the user — the sound died away once the reply was turned down; carrying on")
                bargeInDetector.noteFalseAlarm()
                endDip()
            }
        }
    }

    /** Back to normal volume, whatever the check ended in (or a new reply / turn started under it). */
    private fun endDip() {
        dipping = false
        player.setVolume(1f)
    }

    /** The user spoke over the assistant. Stop it, and carry on as their turn. */
    private fun bargeIn() {
        AppLogger.log(TAG, "Barge-in: the user is speaking over the assistant (${bargeInDetector.summary()})")
        driverSpoke = true
        replyAudio = null
        // Cut the reply off at once, and anything of it still on its way from the server. The flag goes
        // up BEFORE the flush: the other way round, a chunk arriving in between slipped through and played.
        discardReply = !turnCompleted
        // Talking over the greeting makes it an ordinary conversation: it is not ended after the reply to what was said.
        openingTurn = false
        quietEnd = false
        pendingUser.clear()
        pendingActions.clear()
        player.stopAndFlush(keepMusicDown = true)
        endDip() // the next reply starts at full volume
        transcript.clear()
        awaitingSpokenReply = false
        endAfterReply = false
        unansweredTurns = 0
        nextStepJob?.cancel()
        responseWatchdog?.cancel()
        doneChimeJob?.cancel()

        // What was heard just before it was noticed, then live — except that if the server is still finishing
        // the reply that was cut off, speech sent now is ignored or comes back as a fragment, so it is kept
        // until the server is ready.
        val heard = synchronized(preRoll) { preRoll.toList().also { preRoll.clear() } }
        if (discardReply) {
            utteranceHold.begin(heard)
            AppLogger.log(TAG, "The server is still finishing the reply that was cut off — holding the interruption")
            holdJob?.cancel()
            holdJob = scope.launch {
                delay(HOLD_MAX_MS)
                releaseHeldSpeech("waited ${HOLD_MAX_MS}ms")
            }
        } else {
            heard.forEach { liveClient.sendAudioChunk(it) }
        }
        endpointer = newEndpointer().also { it.beginMidSpeech(bargeInDetector.ambient) }
        replyAudioStarted = false
        turnCompleted = false
        responseTimeoutMs = BARGE_IN_RESPONSE_TIMEOUT_MS
        gate = Gate.OPEN
        armListenTimeouts(afterBargeIn = true)
        scope.launch { onStatus?.invoke(TurnStatus.Listening) }
    }

    /**
     * Sends the interruption that was being held back — in order, followed by a silence tail if the user has
     * already finished speaking so the server hears the pause — and stops dropping the server's output: what
     * comes next is the answer to it. Called when the old reply's turn completes, when the server reports the
     * interruption, or after [HOLD_MAX_MS]; whichever happens first.
     */
    private fun releaseHeldSpeech(reason: String) {
        if (!utteranceHold.isHolding) return
        holdJob?.cancel()
        discardReply = false
        val chunks = utteranceHold.release { liveClient.sendAudioChunk(it) }
        if (gate == Gate.SILENT) {
            repeat(SILENCE_TAIL_CHUNKS) { liveClient.sendAudioChunk(ByteArray(SILENCE_CHUNK_BYTES)) }
            // The "no answer" timer started when the user stopped talking, which may have been well before the
            // server actually received any of it: count from now.
            armResponseWatchdog()
        }
        AppLogger.log(TAG, "Released the held interruption ($chunks chunks, $reason)")
    }

    /**
     * Song PLUS 1.7.11: keeps the reply's audio while it is short enough to be one of the offline cache's phrases; past
     * that it is let go (nothing long is ever kept, and nothing at all when the cache is off — it decides on capture).
     */
    private fun keepForPhraseCache(pcm: ByteArray) {
        val buffer = replyAudio ?: return
        if (buffer.size() + pcm.size > com.bydassistantng.phrases.PhraseCacheStore.MAX_CLIP_BYTES) {
            replyAudio = null
            return
        }
        buffer.write(pcm)
    }

    /** Ends the user's utterance (the listening cap, or the end of speech seen by [endpointer]) — the
     * server's own voice-activity detection also ends it on its own. The conversation carries on:
     * this is "I've finished talking", not "stop". */
    fun stopListening() {
        if (!isListening) return
        if (heardRealSpeech()) driverSpoke = true
        gate = Gate.SILENT
        listenCapJob?.cancel()
        // "Got it, thinking" — the only audible sign between finishing a sentence and the reply.
        earcons.play(Earcon.THINKING)
        // Without this the UI keeps saying "Listening…" until the model's first transcript arrives.
        scope.launch { onStatus?.invoke(TurnStatus.Thinking) }
        armResponseWatchdog(firstWait = true)
    }

    /** Ends the whole conversation right now: stops the mic and any reply being spoken, closes the
     * session, and says so with the "done" tone. Safe to call at any time. */
    fun endConversation(quiet: Boolean = false) {
        AppLogger.log(TAG, "Conversation ended")
        // Before the flush: replies the server had already sent are waiting to be handled, and handled after the flush they
        // started a new sound that played on, over whatever came next (seen on the drive, 10 to 14 ms after this line).
        conversationActive = false
        player.stopAndFlush()
        close()
        // The next press finds a connection to the server already open (see [GeminiLiveClient.preconnect]).
        keepConnectionWarm()
        // Song PLUS 1.7.11: an idle moment to fill the offline phrase cache (only on Wi-Fi, see [OfflinePhrases]).
        offlinePhrases.prewarmSoon()
        if (!quiet) earcons.play(Earcon.DONE)
        scope.launch { onStatus?.invoke(TurnStatus.Done) }
    }

    /**
     * Song PLUS 1.7.11: a phone call started. The conversation ends at once, without a tone (it would be heard in the
     * call), the reply stops, and the microphone is let go before anything else, so the call has it.
     */
    fun endForPhoneCall() {
        if (!conversationActive && !recorder.isRecording) return
        AppLogger.log(TAG, "Phone call — ending the conversation and letting go of the microphone")
        conversationActive = false
        recorder.stop()
        player.stopAndFlush()
        close()
        scope.launch { onStatus?.invoke(TurnStatus.Done) }
    }

    /**
     * The model asked to say something outside the car: switch the car over, then let it speak. Everything it
     * says from here to the end of its turn is heard on the exterior speaker only.
     *
     * When the car's helper is already running the switch is made while the model is starting to speak (the
     * audio waits for it), so the announcement is not delayed by it; otherwise the answer waits for the switch.
     */
    private suspend fun speakOutside(call: GeminiFunctionCall, report: suspend (TurnStatus) -> Unit): JsonObject {
        val message = SpeakOutsideTool.message(call) ?: return SpeakOutsideTool.refused("there was no message to say")
        if (!vehicleControlEnabledForSession || !exteriorSpeakerForSession || !player.canSpeakOutside) {
            return SpeakOutsideTool.refused("the exterior speaker is not available")
        }
        val volume = SpeakOutsideTool.volume(call) ?: preferencesRepository.exteriorVolume.first()
        report(TurnStatus.DispatchingCommand(AppLanguage.string(context, R.string.banner_speak_outside)))
        if (!player.beginOutside(volume, waitForSwitch = !player.outsideReady)) {
            return SpeakOutsideTool.refused("the car did not switch to the exterior speaker")
        }
        AppLogger.log(TAG, "Speaking outside the car (${volume.word}): \"$message\"")
        return SpeakOutsideTool.ready(message)
    }

    /** The model asked for a sound effect outside the car: it plays on its own track, and the cabin carries on. */
    private suspend fun playSoundOutside(call: GeminiFunctionCall, report: suspend (TurnStatus) -> Unit): JsonObject {
        val effects = player.soundEffects
        if (!vehicleControlEnabledForSession || !exteriorSpeakerForSession || effects.isEmpty()) {
            return PlaySoundOutsideTool.refused("the exterior speaker is not available")
        }
        val effect = PlaySoundOutsideTool.effect(call, effects) ?: return PlaySoundOutsideTool.refused("there is no such sound")
        val volume = PlaySoundOutsideTool.volume(call) ?: preferencesRepository.exteriorVolume.first()
        report(TurnStatus.DispatchingCommand(AppLanguage.string(context, R.string.banner_play_sound_outside)))
        AppLogger.log(TAG, "Playing \"${effect.name}\" outside the car (${volume.word})")
        scope.launch {
            val pcm = player.renderEffect(effect.name)
            val played = pcm != null && try {
                player.playEffectOutside(pcm, volume)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.logError(TAG, "Sound effect failed", e)
                false
            }
            if (!played) {
                AppLogger.log(TAG, "Could not play \"${effect.name}\" on the exterior speaker")
                earcons.play(Earcon.ERROR)
            }
        }
        return PlaySoundOutsideTool.playing(effect)
    }

    /**
     * The model asked for a drive mode. The car decides: the answer says which mode it is really in afterwards,
     * or why nothing was sent (moving, no link to the car).
     */
    private suspend fun setDriveMode(call: GeminiFunctionCall, report: suspend (TurnStatus) -> Unit): JsonObject {
        val mode = SetDriveModeTool.mode(call) ?: return SetDriveModeTool.refused("that is not a mode the car can be asked for")
        val switch = driveModeSwitch
        if (!vehicleControlEnabledForSession || !driveModesForSession || switch == null) {
            return SetDriveModeTool.refused("drive modes are not available")
        }
        // The model sometimes asks again straight after a success: answer from the first result, without the car.
        driveModeRepeats.repeatOf(mode, SystemClock.elapsedRealtime())?.let { first ->
            AppLogger.log(TAG, "Drive mode ${mode.word}: asked again within moments — answered from the first result")
            return SetDriveModeTool.alreadyDone(first)
        }
        report(TurnStatus.DispatchingCommand(AppLanguage.string(context, R.string.banner_drive_mode, mode.label)))
        val outcome = switch.switchTo(mode)
        driveModeRepeats.record(mode, outcome, SystemClock.elapsedRealtime())
        AppLogger.log(TAG, "Drive mode ${mode.word}: $outcome")
        return SetDriveModeTool.answer(outcome)
    }

    /** Adds a piece of what the user said to the exchange in progress (fragments arrive as they are recognised). */
    private fun noteUserWords(text: String) {
        if (text.isBlank()) return
        if (pendingUser.isNotEmpty() && !pendingUser.last().isWhitespace() && !text.first().isWhitespace()) pendingUser.append(' ')
        pendingUser.append(text)
    }

    /** The driver's own terms that must never reach the offline voice cache (their names, and what was remembered). */
    private fun personalTerms(): List<String> {
        val id = identityForSession.cleaned()
        return (listOf(id.driver, id.car, id.assistant) + factsForSession.map { it.text })
            .map { it.trim() }.filter { it.length >= 2 }
    }

    /** The exchange in progress is complete: it is kept, briefly, so that a follow-up in the next conversation works. */
    private suspend fun recordExchange() {
        val user = pendingUser.toString()
        val actions = pendingActions.toList()
        val assistant = transcript.toString()
        pendingUser.clear()
        pendingActions.clear()
        if (!shortTermForSession) return
        try {
            memory.recordExchange(user, assistant, actions)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.logError(TAG, "Could not keep the exchange", e)
        }
    }

    private suspend fun remember(call: GeminiFunctionCall, report: suspend (TurnStatus) -> Unit): JsonObject {
        if (!longTermForSession) return RememberTool.refused()
        val fact = RememberTool.fact(call) ?: return RememberTool.answer(AddOutcome.Empty)
        report(TurnStatus.DispatchingCommand(AppLanguage.string(context, R.string.banner_remember)))
        val outcome = memory.addFact(fact)
        if (outcome is AddOutcome.Added) factsForSession = factsForSession + outcome.fact
        return RememberTool.answer(outcome)
    }

    private suspend fun forgetMemory(call: GeminiFunctionCall, report: suspend (TurnStatus) -> Unit): JsonObject {
        if (!longTermForSession) return ForgetMemoryTool.refused()
        val match = ForgetMemoryTool.match(call) ?: return ForgetMemoryTool.answer(0)
        report(TurnStatus.DispatchingCommand(AppLanguage.string(context, R.string.banner_forget)))
        val removed = memory.forget(match)
        if (removed > 0) factsForSession = memory.currentFacts()
        return ForgetMemoryTool.answer(removed)
    }

    /** Gives up on a turn the server never answers. In a conversation that means listening again —
     * unless it keeps happening, which means something is wrong and listening forever won't fix it. */
    private fun armResponseWatchdog(firstWait: Boolean = false) {
        responseWatchdog?.cancel()
        responseWatchdog = scope.launch {
            val timeout = if (firstWait) FIRST_RESPONSE_TIMEOUT_MS.coerceAtMost(responseTimeoutMs) else responseTimeoutMs
            delay(timeout)
            AppLogger.log(TAG, "No server response ${timeout}ms after the user finished — giving up on this turn (sent $chunksThisTurn audio chunks; ${liveClient.serverMessageCount} server messages on this session)")
            when {
                // Song PLUS 1.7.10: not straight away — endConversation() flushes the speakers, and the goodbye may
                // still be playing. resumeAfterReply waits until it has been heard, then ends (endAfterReply).
                endAfterReply -> resumeAfterReply()
                conversationActive && ++unansweredTurns < MAX_UNANSWERED_TURNS -> resumeAfterReply(reopenQuickly = true)
                // Song PLUS 1.7.6: the session is open and the server keeps saying nothing (seen on the car: every turn of
                // five conversations). Ending with the ordinary "done" tone told the driver nothing; say what happened.
                // 1.7.8: only when it has said nothing in the whole conversation. After it has answered, two turns
                // with no answer are almost always two noises taken for speech, and "Gemini did not answer" was wrong.
                conversationActive && !serverAnsweredInConversation -> {
                    AppLogger.log(TAG, "The server did not answer $unansweredTurns turns in a row — telling the driver and ending the conversation")
                    awaitReplyHeard(0) // Song PLUS 1.7.11: whatever is still playing is heard first
                    if (conversationActive) fail(AppLanguage.string(context, R.string.err_no_answer))
                }
                else -> {
                    // Song PLUS 1.7.11: endConversation() flushes the speakers; what is still playing is heard first.
                    awaitReplyHeard(END_TAIL_MS)
                    if (conversationActive) endConversation()
                }
            }
        }
    }

    /** Tears down the session (WebSocket + mic). Safe to call even if nothing is active. Does NOT
     * stop audio already queued for playback — [LivePcmPlayer] keeps draining its buffer on its own
     * once queued, so closing here can't cut off the tail end of a reply that already arrived. */
    fun close(keepSession: Boolean = false) {
        conversationActive = false
        endAfterReply = false
        listenCapJob?.cancel()
        listenCapJob = null
        responseWatchdog?.cancel()
        responseWatchdog = null
        nextStepJob?.cancel()
        nextStepJob = null
        doneChimeJob?.cancel()
        doneChimeJob = null
        QuickCommands.endTap()
        recorder.stop()
        calls.stop(onPhoneCall)
        cabinNoise.estimate()?.let { lastNoise = it to SystemClock.elapsedRealtime() }
        cabinNoise.stop()
        player.endConversationMusic()
        player.endConversationVolume()
        scheduleHeadrestRelease()
        gate = Gate.BLOCKED
        endDip()
        // What is being said outside the car is heard to the end before the speaker is switched back.
        if (player.speakingOutside) scope.launch { player.endOutside() }
        // A "play X" that was asked for during this conversation gets its last step now that nothing is listening.
        PlaybackFollowUp.startPending(context)
        holdJob?.cancel()
        holdJob = null
        utteranceHold.discard()
        synchronized(preRoll) { preRoll.clear() }
        if (!keepSession) {
            eventJob?.cancel()
            eventJob = null
            liveClient.close()
        }
    }

    /** What comes after a finished reply: wait for it to actually be heard, then listen again — or, if
     * the user asked to stop, say goodbye with the "done" tone and close. */
    private fun resumeAfterReply(reopenQuickly: Boolean = false) {
        nextStepJob?.cancel()
        nextStepJob = scope.launch {
            // The server streams audio faster than real time, so turn-complete arrives while most of
            // the reply is still queued to play.
            // Nothing of the reply is in the cabin after an announcement made outside, so there is no tail to keep the
            // listening tone off; with the headrest as the speaker that tone waits for the exterior switch anyway.
            val announcedOutside = player.speakingOutside && player.voiceChannel.enabled && player.voiceChannel.speaker == VoiceSpeaker.HEADREST
            awaitReplyHeard(if (reopenQuickly || announcedOutside) 0 else REOPEN_DELAY_MS)
            if (!conversationActive) return@launch
            // An announcement made outside the car is over: wait for its tail, then the cabin has the next reply.
            player.endOutside()
            if (!conversationActive) return@launch

            if (endAfterReply && pendingContinuation == null) {
                // Song PLUS 1.7.10: endConversation() flushes the track, so give the car's audio path its own delay first.
                delay(END_TAIL_MS)
                awaitReplyHeard(0)
                if (!conversationActive) return@launch
                endConversation(quiet = quietEnd)
                return@launch
            }
            // Song PLUS edition: the server warned it is about to close this session. Moving now, in the gap
            // between the reply and the next question, is the difference between a seamless conversation and a
            // sentence cut in half a few seconds from now.
            if ((!liveClient.isOpen || goingAway) && !reconnect()) {
                val offline = liveClient.lastSetupFailure == FailureKind.NO_NETWORK ||
                    (liveClient.lastSetupTimedOut && !NetworkState.isOnline(context))
                fail(
                    if (offline) UserMessages.text(context, FailureKind.NO_NETWORK) else AppLanguage.string(context, UserMessages.CONNECTION_LOST),
                    offline = offline,
                )
                return@launch
            }
            // Cheap when it is already running; keeps the idle timer from shutting it down mid-conversation.
            if (vehicleControlEnabledForSession) warmUpHelpers()
            transcript.clear()
            // Song PLUS 1.7.11: never listen again into a phone call.
            if (calls.inCall()) {
                endForPhoneCall()
                return@launch
            }
            if (!recorder.isRecording && !recorder.start(onChunk = ::onMicChunk)) {
                fail(AppLanguage.string(context, R.string.err_mic_reopen))
                return@launch
            }
            // Song PLUS 1.7.10: the link dropped mid-answer: have the rest of it said before the driver's turn.
            val continuation = pendingContinuation
            if (continuation != null) {
                pendingContinuation = null
                beginContinuation(continuation)
                return@launch
            }
            openGate()
            onStatus?.invoke(TurnStatus.Listening)
        }
    }

    /**
     * Song PLUS 1.7.10: waits until what has been written to the speakers has been played, plus [extraMs]. The player's
     * remaining time can grow while waiting (a chunk still being written when the wait began), so it is looked at again
     * until it reads zero — at most a few seconds more, so a stuck track cannot hold the conversation.
     */
    private suspend fun awaitReplyHeard(extraMs: Long) {
        delay(player.remainingPlaybackMs() + extraMs)
        var rounds = 0
        while (conversationActive && rounds++ < 20) {
            val left = player.remainingPlaybackMs()
            if (left <= 0L) break
            delay(left + 50)
        }
    }

    /**
     * Song PLUS 1.7.10: called when the session broke. If that happened while the assistant was in the middle of saying
     * an answer, remember to ask the new session to finish it (once per answer). Nothing is asked when no audio of the
     * answer had arrived yet (a function call may be in progress, and it must never be run twice).
     */
    private fun noteCutOffAnswer() {
        val midAnswer = replyAudioStarted && !turnCompleted && !discardReply && !continuedThisTurn
        if (!midAnswer) return
        continuedThisTurn = true
        pendingContinuation = ReplyContinuation.prompt(heard = transcript.toString(), asked = pendingUser.toString())
        AppLogger.log(TAG, "The link dropped in the middle of an answer (${transcript.length} characters heard) — it will be finished on the new session")
    }

    /** Ends the conversation because something broke. The status is reported from a fresh coroutine:
     * [close] cancels the one this usually runs in, which would swallow a report made after it. */
    private fun fail(message: String, offline: Boolean = false) {
        val report = onStatus
        earcons.play(if (offline) Earcon.OFFLINE else Earcon.ERROR)
        close()
        scope.launch { report?.invoke(TurnStatus.Failed(message)) }
    }

    /** The server closes an idle session after a while. The model loses the earlier turns when that
     * happens, but the conversation itself carries on. */
    private suspend fun reconnect(): Boolean {
        goingAway = false
        val resume = liveClient.canResume
        AppLogger.log(
            TAG,
            "Opening a new Live session" + if (resume) " and resuming the conversation on it" else " (the earlier turns are lost)",
        )
        // Try again across a short window rather than giving up on the first attempt: on a moving car's dongle the
        // link is often back within a second or two, and a single failed attempt is exactly what the driver heard
        // as the conversation cutting off and never coming back. A genuinely dead link fails every attempt and the
        // window then ends the conversation honestly.
        val deadline = SystemClock.elapsedRealtime() + RECONNECT_WINDOW_MS
        var attempt = 0
        var resumeNow = resume
        while (conversationActive) {
            attempt++
            if (openSession(resume = resumeNow)) {
                if (attempt > 1) AppLogger.log(TAG, "Reconnected on attempt $attempt")
                return true
            }
            // Song PLUS 1.7.11: a resumption handle the server turned down is not tried again for the whole window.
            val keep = LiveSessionRules.resumeNextAttempt(resumeNow, liveClient.lastSetupFailure, liveClient.lastSetupTimedOut)
            if (resumeNow && !keep) {
                AppLogger.log(TAG, "The server did not take the resumption handle (${liveClient.lastSetupFailure}) — opening a fresh session")
                liveClient.forgetResumption()
                resumeNow = false
                continue
            }
            if (SystemClock.elapsedRealtime() >= deadline) {
                AppLogger.log(TAG, "Could not reopen the session within ${RECONNECT_WINDOW_MS}ms ($attempt attempt(s)) — giving up")
                return false
            }
            delay(RECONNECT_RETRY_DELAY_MS)
        }
        return false
    }

    private suspend fun handleEvent(event: LiveEvent) {
        val report = onStatus ?: return
        // After the conversation has ended, what the server had already sent is not for anyone: no sound, no tool call.
        if (!conversationActive && event !is LiveEvent.Closed && event !is LiveEvent.Failed) {
            if (event is LiveEvent.Audio && !loggedLateReply) {
                loggedLateReply = true
                AppLogger.log(TAG, "Dropped a reply that arrived after the conversation ended")
            }
            return
        }
        // Which "generation" of playback this event belongs to: if the reply is cut off before its audio
        // is written, the write is dropped (see [LivePcmPlayer.currentEpoch]).
        val playbackEpoch = player.currentEpoch

        // The user cut a reply off locally: what is left of it in flight is dropped, until the server
        // acknowledges the interruption.
        if (discardReply) {
            when (event) {
                is LiveEvent.Audio, is LiveEvent.OutputTranscript -> return
                LiveEvent.Interrupted -> {
                    discardReply = false
                    releaseHeldSpeech("the server reported the interruption")
                }
                LiveEvent.TurnComplete -> {
                    // The reply the user cut off finished generating on the server; not the one that follows.
                    AppLogger.log(TAG, "Turn complete (of the reply the user cut off) — ignored")
                    discardReply = false
                    releaseHeldSpeech("the cut-off reply's turn completed")
                    return
                }
                else -> Unit
            }
        }

        // The server has started answering, so the user's part is over. Nothing of the mic goes up from
        // here until the reply is done or the user talks over it (see [Gate.BLOCKED]).
        if (gate != Gate.BLOCKED && (event is LiveEvent.Audio || event is LiveEvent.OutputTranscript || event is LiveEvent.ToolCall)) {
            AppLogger.log(TAG, "Server is answering — mic audio stays local (${endpointer.summary()})")
            listenCapJob?.cancel()
            gate = Gate.BLOCKED
            synchronized(preRoll) { preRoll.clear() }
        }
        // The first sound of a reply starts a fresh echo calibration.
        if ((event is LiveEvent.Audio || event is LiveEvent.OutputTranscript) && !replyAudioStarted) {
            bargeInDetector.startReply()
            endDip()
            replyAudioStarted = true
        }

        // Any server activity after the user finished proves it's still working on the turn.
        when (event) {
            LiveEvent.TurnComplete, is LiveEvent.Failed, is LiveEvent.Closed -> responseWatchdog?.cancel()
            else -> if (!isListening) armResponseWatchdog()
        }
        if (event is LiveEvent.Audio || event is LiveEvent.OutputTranscript || event is LiveEvent.InputTranscript || event is LiveEvent.ToolCall) {
            serverAnsweredInConversation = true
        }
        if (event is LiveEvent.Audio || event is LiveEvent.OutputTranscript) {
            awaitingSpokenReply = false
            unansweredTurns = 0
            responseTimeoutMs = RESPONSE_TIMEOUT_MS
        }

        when (event) {
            is LiveEvent.Audio -> withContext(Dispatchers.IO) {
                QuickCommands.assistantSpeaking()
                val pcm = Base64.decode(event.pcmBase64, Base64.NO_WRAP)
                player.playChunk(pcm, playbackEpoch)
                // Song PLUS 1.7.11: the reply is under way; a stall in it is not its end (see [LivePcmPlayer.replyTurnOpen]).
                if (player.currentEpoch == playbackEpoch) player.replyTurnOpen = true
                keepForPhraseCache(pcm)
            }
            is LiveEvent.OutputTranscript -> {
                transcript.append(event.text)
                report(TurnStatus.Speaking(transcript.toString().trim(), languageForSession))
            }
            is LiveEvent.InputTranscript -> {
                if (event.text.isNotBlank()) driverSpoke = true
                AppLogger.log(TAG, "heard: \"${event.text}\"")
                if (shortTermForSession) noteUserWords(event.text)
            }
            is LiveEvent.ToolCall -> {
                awaitingSpokenReply = true
                val responses = event.calls.map { call ->
                    AppLogger.log(TAG, "Tool call: ${call.name}(${call.args})")
                    if (shortTermForSession && call.name != RememberTool.FUNCTION_NAME && call.name != ForgetMemoryTool.FUNCTION_NAME) {
                        val action = RecentExchanges.describeCall(
                            call.name,
                            call.args.mapValues { (_, value) -> (value as? JsonPrimitive)?.content ?: value.toString() },
                        )
                        // A model that repeats a call is not a longer list of things done.
                        if (pendingActions.lastOrNull() != action) pendingActions += action
                    }
                    val result = if (!OpeningGuard.allows(call.name, driverSpoke)) {
                        // Song PLUS 1.7.11: the greeting never sends a command to the car.
                        AppLogger.log(TAG, "Refused ${call.name}: the driver has not asked for anything yet (greeting)")
                        OpeningGuard.refusal()
                    } else if (call.name == END_CONVERSATION_FUNCTION) {
                        // Ends once the goodbye the model is about to say has been heard.
                        endAfterReply = true
                        buildJsonObject { put("status", "ok") }
                    } else if (call.name == SpeakOutsideTool.FUNCTION_NAME) {
                        speakOutside(call, report)
                    } else if (call.name == PlaySoundOutsideTool.FUNCTION_NAME) {
                        playSoundOutside(call, report)
                    } else if (call.name == SetDriveModeTool.FUNCTION_NAME) {
                        setDriveMode(call, report)
                    } else if (call.name == RememberTool.FUNCTION_NAME) {
                        remember(call, report)
                    } else if (call.name == ForgetMemoryTool.FUNCTION_NAME) {
                        forgetMemory(call, report)
                    } else {
                        VehicleFunctionDispatcher.dispatch(call, vehicleControlEnabledForSession, vehicleController, context, cluster = clusterForSession) { displayName ->
                            report(TurnStatus.DispatchingCommand(displayName))
                        }.also { answer ->
                            // Music or a video is about to play through the speakers: the microphone would
                            // only hear it, so the conversation ends once the short confirmation is spoken.
                            if (call.name == PlayMediaTool.FUNCTION_NAME && (answer["status"] as? JsonPrimitive)?.content == "ok") {
                                endAfterReply = true
                            }
                        }
                    }
                    LiveFunctionResponse(id = call.id, name = call.name, response = result)
                }
                liveClient.sendToolResponses(responses)
            }
            LiveEvent.Interrupted -> {
                // The server heard the user over the reply (a barge-in it noticed itself, or ours reaching it).
                AppLogger.log(TAG, "Server reports the reply was interrupted")
                // What came before was cut short; the next exchange starts from what the user says now.
                pendingUser.clear()
                pendingActions.clear()
                interruptedAtMs = SystemClock.elapsedRealtime()
                player.stopAndFlush(keepMusicDown = true)
                transcript.clear()
                replyAudio = null // a cut-off reply is never kept as a phrase
            }
            LiveEvent.TurnComplete -> {
                if (SystemClock.elapsedRealtime() - interruptedAtMs < INTERRUPTED_TURN_COMPLETE_WINDOW_MS) {
                    // The end of the turn the user cut short, not of the reply that will follow.
                    AppLogger.log(TAG, "Turn complete (of the interrupted reply) — ignored")
                    interruptedAtMs = 0
                    return
                }
                if (awaitingSpokenReply) {
                    // The model handed over a function call; its spoken reply is still to come.
                    AppLogger.log(TAG, "Tool-call turn complete — waiting for the spoken reply")
                    armResponseWatchdog()
                    return
                }
                AppLogger.log(TAG, "Turn complete (${bargeInDetector.summary()})")
                // What the assistant said, for working out why it answered as it did. Debug builds only.
                if (BuildConfig.DEBUG && transcript.isNotBlank()) AppLogger.log(TAG, "said: \"${transcript.toString().trim()}\"")
                if (ReplyLanguage.matches(languageForSession, transcript.toString()) == false) {
                    AppLogger.log(TAG, "The reply was not in the language that is set ($languageForSession)")
                }
                if (openingTurn) {
                    openingTurn = false
                    val asks = OpeningReply.asksSomething(transcript.toString())
                    AppLogger.log(TAG, if (asks) "The opening asks something — listening for the answer" else "The opening asks nothing — the conversation ends after it")
                    if (!asks) endAfterReply = true
                }
                // Song PLUS 1.7.11: a reply that is, as a whole, one of the offline cache's phrases is kept for offline use.
                replyAudio?.takeIf { it.size() > 0 && !discardReply }?.let { buffer ->
                    val answerText = transcript.toString().trim()
                    val replyBytes = buffer.toByteArray()
                    // The fixed-phrase cache: a reply that is, as a whole, one of the catalog's phrases.
                    offlinePhrases.captureFromLive(answerText, replyBytes)
                    // Song PLUS 1.7.12: the dynamic voice cache — a general question with a general answer, kept so the
                    // same question is answered in the assistant's own voice offline. Only when the driver actually asked
                    // something (never the greeting) and nothing personal is in the words (see VoicePrivacy).
                    val question = pendingUser.toString().trim()
                    if (driverSpoke && question.isNotEmpty()) {
                        offlinePhrases.captureAnswerFromLive(question, answerText, replyBytes, personalTerms())
                    }
                }
                replyAudio = java.io.ByteArrayOutputStream()
                player.replyTurnOpen = false
                recordExchange()
                turnCompleted = true
                listenCapJob?.cancel()
                transcript.clear()
                // A turn that got through says the link is working again: the budget is for a run of failures.
                recovery.reset()
                if (conversationActive) resumeAfterReply()
            }
            // A failed connection ends the conversation — it used to leave the mic open and capturing
            // into a dead socket forever.
            is LiveEvent.Failed -> {
                AppLogger.logError(TAG, "Live session failed: ${event.reason} (${event.kind})")
                // Song PLUS edition: a link that wobbled is not the end of the conversation. The audio already
                // received keeps playing, and a new session is opened behind it — resumed, so the model still knows
                // what was being talked about. The budget in [SessionRecovery] is what stops this becoming a loop.
                // Mid-conversation the link was working moments ago, so a network blip is worth the bounded retry in
                // reconnect() rather than an instant "connection lost" — the instantaneous network reading is false
                // during the very drop we want to ride out. The retry window gives up honestly if the link is truly gone.
                val recoverable = conversationActive &&
                    recovery.allow(event.kind, networkUsable = true, SystemClock.elapsedRealtime())
                player.replyTurnOpen = false
                replyAudio = null
                if (recoverable) {
                    AppLogger.log(TAG, "Recovering the conversation on a new session (attempt ${recovery.spent})")
                    noteCutOffAnswer()
                    listenCapJob?.cancel()
                    gate = Gate.BLOCKED
                    resumeAfterReply(reopenQuickly = true)
                } else {
                    fail(UserMessages.text(context, event.kind), offline = event.kind == FailureKind.NO_NETWORK)
                }
            }
            is LiveEvent.GoAway -> {
                goingAway = true
                // Song PLUS 1.7.11: while the driver's turn is open and nothing has been said, move now: waiting would let
                // the server close the session in the middle of what the driver is about to say, or of the answer.
                if (LiveSessionRules.moveNowOnGoAway(isListening, endpointer.speechDetected, player.remainingPlaybackMs() > 0)) {
                    AppLogger.log(TAG, "The server will close this session (timeLeft=${event.timeLeft}) — moving now, nothing has been said yet")
                    listenCapJob?.cancel()
                    gate = Gate.BLOCKED
                    resumeAfterReply(reopenQuickly = true)
                } else {
                    AppLogger.log(TAG, "The server will close this session (timeLeft=${event.timeLeft}) — moving at the next break")
                }
            }
            is LiveEvent.Closed -> {
                player.replyTurnOpen = false
                replyAudio = null
                if (conversationActive) {
                    // Song PLUS 1.7.11: a close that will happen again (a refused key, a used-up quota, a request the server
                    // calls invalid) is said, not retried; any other is picked up — within the same budget as a failure, so
                    // a server that keeps closing at once cannot turn into a loop.
                    val recoverable = LiveSessionRules.closeIsRecoverable(event.code, event.reason) &&
                        recovery.allow(FailureKind.OTHER, networkUsable = true, SystemClock.elapsedRealtime())
                    if (!recoverable) {
                        AppLogger.log(TAG, "Session closed by the server (code ${event.code}) — not recoverable, ending the conversation")
                        awaitReplyHeard(0)
                        if (conversationActive) fail(UserMessages.text(context, LiveSessionRules.closeKind(event.code, event.reason)))
                        return
                    }
                    // The server closed the session (they time out). Listening again re-opens it.
                    AppLogger.log(TAG, "Session closed by the server (code ${event.code}) — the conversation continues on a new one")
                    noteCutOffAnswer()
                    listenCapJob?.cancel()
                    gate = Gate.BLOCKED
                    resumeAfterReply(reopenQuickly = true)
                } else {
                    report(TurnStatus.Done)
                }
            }
        }
    }
}
