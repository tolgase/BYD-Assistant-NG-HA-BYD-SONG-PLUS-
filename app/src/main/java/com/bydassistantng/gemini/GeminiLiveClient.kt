package com.bydassistantng.gemini

import android.os.SystemClock
import android.util.Base64
import com.bydassistantng.util.AppLogger
import com.bydassistantng.util.NetworkDebug
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "GeminiLiveClient"
private const val LIVE_WS_URL = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
private const val LIVE_HOST_URL = "https://generativelanguage.googleapis.com/"
private const val INPUT_AUDIO_MIME = "audio/pcm;rate=16000"

/**
 * Song PLUS 1.7.6: the top-level fields of a server message this client reads. A message made only of other fields (an
 * error, a kind added later) used to be dropped without a trace, which left "the server says nothing" undiagnosable.
 */
internal object LiveMessageKeys {
    val KNOWN = setOf("setupComplete", "serverContent", "toolCall", "toolCallCancellation", "goAway", "sessionResumptionUpdate", "usageMetadata")

    /** The top-level field names of [text] that the client does not read; empty when it reads them all or [text] is not a JSON object. */
    fun unknown(text: String): List<String> = runCatching {
        (Json.parseToJsonElement(text) as? JsonObject)?.keys?.filter { it !in KNOWN }.orEmpty()
    }.getOrDefault(emptyList())
}

/** One session's worth of events, delivered in order; [Closed]/[Failed] always end the sequence. */
sealed interface LiveEvent {
    data class Audio(val pcmBase64: String) : LiveEvent
    data class InputTranscript(val text: String) : LiveEvent
    data class OutputTranscript(val text: String) : LiveEvent
    data class ToolCall(val calls: List<GeminiFunctionCall>) : LiveEvent
    data object TurnComplete : LiveEvent
    data object Interrupted : LiveEvent
    data class Failed(val reason: String, val kind: FailureKind = FailureKind.OTHER) : LiveEvent
    /** Song PLUS 1.7.11: with the close code and reason, so a close that will happen again is not retried in a loop. */
    data class Closed(val code: Int = 1000, val reason: String = "") : LiveEvent

    /** The server is about to close this session. Song PLUS edition: a cue to move to a new one at the next break. */
    data class GoAway(val timeLeft: String?) : LiveEvent
}

/**
 * Raw OkHttp WebSocket client for the Live API's `BidiGenerateContent` protocol — deliberately no
 * SDK, matching this project's plain-OkHttp approach everywhere else. Manages one session at a
 * time: [connectAndSetup] opens a fresh connection, [close] tears it down. Callers own turn-level
 * orchestration ([LiveConversationController]); this class only knows the wire protocol.
 */
@Singleton
class GeminiLiveClient @Inject constructor() {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val httpClient = OkHttpClient.Builder()
        .pingInterval(15, TimeUnit.SECONDS)
        .build()

    // The same pool and dispatcher, speaking the one protocol a WebSocket upgrade uses (HTTP/1.1): a connection
    // opened by it is one the next session's socket can take over, skipping DNS, TCP and TLS.
    private val preconnectClient by lazy { httpClient.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).build() }
    @Volatile private var preconnectedAtMs = 0L
    @Volatile private var setupSentAtMs = 0L

    /**
     * Song PLUS edition: the handle that reopens the session the server last said was resumable.
     *
     * Kept across a close on purpose — a socket that dropped mid-sentence is exactly when it is needed — and
     * forgotten only when a new conversation begins, so one conversation's context is never handed to the next.
     */
    @Volatile private var resumeHandle: String? = null

    /** True when a dropped session can be picked up where it was. */
    val canResume: Boolean get() = resumeHandle != null

    /** Called when a new conversation starts: the previous one's context is not this one's. */
    fun forgetResumption() {
        if (resumeHandle != null) AppLogger.log(TAG, "Forgetting the resumption handle: a new conversation")
        resumeHandle = null
    }

    // Song PLUS 1.7.6: how many messages the server has sent on this session, and which unread fields were already logged.
    private val serverMessages = AtomicInteger(0)
    private val unreadFieldsLogged: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    /** How many messages the server has sent since this session's socket opened (setup included). */
    val serverMessageCount: Int get() = serverMessages.get()

    private var webSocket: WebSocket? = null

    // Song PLUS 1.7.10 (cut-off fix): the buffer between the socket and the conversation is unbounded.
    //
    // It used to hold 64 events, and every event was handed over with tryEmit(), which does not wait: it returns false
    // and the event is simply lost when the buffer is full. The conversation handles events one at a time, and an audio
    // event is handled by AudioTrack.write(), which blocks until the speakers have room — that is, at the speed the reply
    // is spoken. Gemini sends a reply several times faster than real time, so on any answer longer than a few seconds the
    // 64 slots filled up and the rest of the reply was thrown away without a trace: the answer stopped in the middle,
    // and sometimes the turn-complete (or a Failed/Closed) was lost with it. A whole reply is a few hundred kilobytes of
    // base64, so keeping all of it until it has been played costs nothing worth worrying about on the head unit.
    private val events = MutableSharedFlow<LiveEvent>(extraBufferCapacity = Channel.UNLIMITED)
    val eventFlow: SharedFlow<LiveEvent> = events.asSharedFlow()

    // How many events could not be handed over on this session (should stay 0 now; logged so it can never be silent again).
    private val droppedEvents = AtomicInteger(0)

    /** Hands [event] to the conversation; with the unbounded buffer this only fails when nobody is listening. */
    private fun emit(event: LiveEvent) {
        if (!events.tryEmit(event) && events.subscriptionCount.value > 0) {
            val n = droppedEvents.incrementAndGet()
            if (n == 1 || n % 50 == 0) AppLogger.log(TAG, "Could not hand over a server event ($n so far on this session): ${event::class.simpleName}")
        }
    }

    // Bumped on every connect and every close. A closed socket's onClosed/onFailure fires
    // asynchronously — possibly after a brand-new session has already subscribed to [events] — and
    // without this, that stale Closed would be delivered to (and tear down) the new session.
    private val generation = AtomicInteger(0)

    /** True from the moment the server confirms setup until the socket fails, closes or is closed —
     * lets a conversation that sat idle between turns find out the server dropped it. */
    @Volatile var isOpen = false
        private set

    /** Why the last [connectAndSetup] failed, or null if it succeeded (or merely timed out with no
     * error — which on a head unit tethered to a phone usually still means the network). */
    @Volatile var lastSetupFailure: FailureKind? = null
        private set

    @Volatile var lastSetupTimedOut = false
        private set

    /**
     * Opens a connection to the Live API's host and leaves it in the pool, so that the next session's
     * socket can skip the DNS lookup, TCP connect and TLS handshake (about half a second on the head unit's
     * phone-tethered network when they are cold). Fire and forget: a failure only means the next session
     * connects the usual way. Carries no key.
     */
    fun preconnect() {
        if (NetworkDebug.simulateOffline) return
        preconnectedAtMs = SystemClock.elapsedRealtime()
        val request = Request.Builder().url(LIVE_HOST_URL).head().build()
        preconnectClient.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = Unit
            override fun onResponse(call: Call, response: Response) = response.close()
        })
    }

    /**
     * Opens the WebSocket, sends the setup message, and suspends until `setupComplete` arrives or
     * [timeoutMs] elapses. Returns true only if the session is actually ready to receive audio —
     * callers should fall back to the classic REST path on false, not retry indefinitely, since a
     * Live-capable model being a preview model means outright unavailability is a real outcome.
     */
    suspend fun connectAndSetup(
        apiKey: String,
        model: String,
        systemInstruction: GeminiContent,
        tools: List<GeminiTool>?,
        voiceName: String?,
        timeoutMs: Long,
        resume: Boolean = false,
    ): Boolean {
        close()
        lastSetupFailure = null
        lastSetupTimedOut = false
        serverMessages.set(0)
        droppedEvents.set(0)
        unreadFieldsLogged.clear()
        val ready = CompletableDeferred<Boolean>()
        val myGeneration = generation.incrementAndGet()
        fun isCurrent() = generation.get() == myGeneration
        val startedAt = SystemClock.elapsedRealtime()
        var openedAt: Long

        val baseUrl = if (NetworkDebug.simulateOffline) LIVE_WS_URL.replace("generativelanguage.googleapis.com", "offline.invalid") else LIVE_WS_URL
        val request = Request.Builder().url("$baseUrl?key=$apiKey").build()
        webSocket = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                if (!isCurrent()) return
                val setup = LiveClientSetupMessage(
                    setup = LiveSetup(
                        model = "models/$model",
                        generationConfig = LiveGenerationConfig(
                            responseModalities = listOf("AUDIO"),
                            speechConfig = voiceName?.let { LiveSpeechConfig(LiveVoiceConfig(LivePrebuiltVoiceConfig(it))) },
                        ),
                        systemInstruction = systemInstruction,
                        tools = tools,
                        inputAudioTranscription = JsonObject(emptyMap()),
                        outputAudioTranscription = JsonObject(emptyMap()),
                        // Song PLUS edition: always ask for handles; carry one only when resuming.
                        sessionResumption = LiveSessionResumption(handle = if (resume) resumeHandle else null),
                        // Song PLUS 1.7.11: a long conversation is no longer ended by the context limit mid-sentence.
                        contextWindowCompression = LiveContextWindowCompression(LiveSlidingWindow()),
                    ),
                )
                val functions = tools?.sumOf { it.functionDeclarations?.size ?: 0 } ?: 0
                val search = tools?.any { it.googleSearch != null } == true
                openedAt = SystemClock.elapsedRealtime()
                setupSentAtMs = openedAt
                val warm = preconnectedAtMs.takeIf { it > 0 }?.let { "pre-connected ${(startedAt - it) / 1000}s before" } ?: "not pre-connected"
                AppLogger.log(
                    TAG,
                    "WS open, sending setup (model=$model, tools=$functions, search=$search, voice=${voiceName ?: "default"}) " +
                        "[connected in ${openedAt - startedAt}ms, $warm]",
                )
                ws.send(json.encodeToString(LiveClientSetupMessage.serializer(), setup))
            }

            override fun onMessage(ws: WebSocket, text: String) {
                if (isCurrent()) handleServerMessage(text, ready)
            }

            // The Live endpoint can deliver its JSON payloads as binary frames rather than text
            // frames (Google's own SDKs decode both). OkHttp routes binary frames here, and the
            // default implementation silently drops them — which would mean setupComplete never
            // arrives and every session times out for no visible reason.
            override fun onMessage(ws: WebSocket, bytes: ByteString) {
                if (isCurrent()) handleServerMessage(bytes.utf8(), ready)
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                if (!isCurrent()) return
                AppLogger.logError(TAG, "WS failure (http=${response?.code})", t)
                val kind = ConnectionFailures.classify(t, response?.code)
                if (!ready.isCompleted) lastSetupFailure = kind
                isOpen = false
                ready.complete(false)
                emit(LiveEvent.Failed(t.message ?: "WebSocket failure", kind))
            }

            override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                ws.close(1000, null)
                if (!isCurrent()) return
                AppLogger.log(TAG, "WS closing: code=$code reason=$reason")
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                if (!isCurrent()) return
                AppLogger.log(TAG, "WS closed: code=$code reason=$reason")
                if (!ready.isCompleted && code != 1000) lastSetupFailure = ConnectionFailures.classifyClose(code, reason)
                isOpen = false
                ready.complete(false)
                emit(LiveEvent.Closed(code, reason))
            }
        })

        val outcome = withTimeoutOrNull(timeoutMs) { ready.await() }
        val result = outcome ?: false
        if (outcome == null && isCurrent()) lastSetupTimedOut = true
        if (isCurrent()) isOpen = result
        if (!result) AppLogger.log(TAG, "Live setup did not complete within ${timeoutMs}ms (failure=$lastSetupFailure, timedOut=$lastSetupTimedOut)")
        return result
    }

    fun sendAudioChunk(pcm: ByteArray) {
        val message = LiveClientMessage(realtimeInput = LiveRealtimeInput(audio = LiveBlob(Base64.encodeToString(pcm, Base64.NO_WRAP), INPUT_AUDIO_MIME)))
        webSocket?.send(json.encodeToString(LiveClientMessage.serializer(), message))
    }

    /** Tells the server no more audio is coming for now (e.g. the user tapped to stop) — the
     * server can still be reopened for a later turn by simply sending audio again. */
    fun sendAudioStreamEnd() {
        webSocket?.send(json.encodeToString(LiveClientMessage.serializer(), LiveClientMessage(realtimeInput = LiveRealtimeInput(audioStreamEnd = true))))
    }

    /** A message in text, as if said: the model answers it by voice. Used to have the assistant speak first. */
    fun sendText(text: String) {
        webSocket?.send(json.encodeToString(LiveClientMessage.serializer(), LiveClientMessage(realtimeInput = LiveRealtimeInput(text = text))))
    }

    fun sendToolResponses(responses: List<LiveFunctionResponse>) {
        webSocket?.send(json.encodeToString(LiveClientMessage.serializer(), LiveClientMessage(toolResponse = LiveToolResponse(responses))))
    }

    fun close() {
        generation.incrementAndGet() // see [generation]: drop this socket's late callbacks
        isOpen = false
        webSocket?.close(1000, "done")
        webSocket = null
    }

    private fun handleServerMessage(text: String, ready: CompletableDeferred<Boolean>) {
        val message = try {
            json.decodeFromString(LiveServerMessage.serializer(), text)
        } catch (e: Exception) {
            AppLogger.logError(TAG, "Failed to parse server message: $text", e)
            return
        }
        serverMessages.incrementAndGet()
        // Nothing this client reads in it: say what it was (once per field and session) instead of dropping it silently.
        if (message.setupComplete == null && message.serverContent == null && message.toolCall == null &&
            message.toolCallCancellation == null && message.goAway == null && message.sessionResumptionUpdate == null
        ) {
            for (field in LiveMessageKeys.unknown(text)) {
                if (unreadFieldsLogged.add(field)) AppLogger.log(TAG, "Server message with a field this app does not read: $field — ${text.take(400)}")
            }
        }

        if (message.setupComplete != null) {
            AppLogger.log(TAG, "setupComplete received [setup took ${SystemClock.elapsedRealtime() - setupSentAtMs}ms]")
            ready.complete(true)
            return
        }

        message.serverContent?.let { content ->
            content.modelTurn?.parts?.forEach { part ->
                part.inlineData?.let { emit(LiveEvent.Audio(it.data)) }
            }
            content.inputTranscription?.text?.let { emit(LiveEvent.InputTranscript(it)) }
            content.outputTranscription?.text?.let { emit(LiveEvent.OutputTranscript(it)) }
            if (content.interrupted == true) emit(LiveEvent.Interrupted)
            if (content.turnComplete == true) emit(LiveEvent.TurnComplete)
        }

        message.toolCall?.let { emit(LiveEvent.ToolCall(it.functionCalls)) }
        message.goAway?.let {
            AppLogger.log(TAG, "GoAway received: timeLeft=${it.timeLeft}")
            emit(LiveEvent.GoAway(it.timeLeft))
        }
        // Kept only while the server says this point can be resumed from: a handle taken mid-generation is refused.
        message.sessionResumptionUpdate?.let { update ->
            val handle = update.newHandle
            if (update.resumable == true && !handle.isNullOrEmpty()) {
                if (resumeHandle == null) AppLogger.log(TAG, "Session resumption is available on this session")
                resumeHandle = handle
            }
        }
    }
}
