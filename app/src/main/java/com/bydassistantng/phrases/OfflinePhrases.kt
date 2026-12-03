package com.bydassistantng.phrases

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import com.bydassistantng.audio.PhoneCallMonitor
import com.bydassistantng.audio.TextToSpeechEngine
import com.bydassistantng.audio.VoiceChannel
import com.bydassistantng.audio.VoiceSpeaker
import com.bydassistantng.data.AssistantLanguage
import com.bydassistantng.data.AssistantVoices
import com.bydassistantng.data.PreferencesRepository
import com.bydassistantng.data.SecureCredentials
import com.bydassistantng.gemini.LIVE_MODEL_NAME
import com.bydassistantng.greeting.LineLanguage
import com.bydassistantng.greeting.LineLanguages
import com.bydassistantng.util.AppLanguage
import com.bydassistantng.util.AppLogger
import com.bydassistantng.util.NetworkState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

private const val TAG = "OfflinePhrases"
private const val SAMPLE_RATE = 24_000

/**
 * Song PLUS 1.7.11: the offline phrase cache as the rest of the app uses it.
 *
 *  - **Filling it.** A reply of the assistant that is, as a whole, one of the catalog's phrases is kept the first time
 *    it is heard online ([captureFromLive]). Besides that, when the car is on Wi-Fi and idle, the phrases not yet kept are
 *    fetched in the assistant's voice and language ([prewarmSoon]); on any other connection only the few that were found
 *    missing while offline are fetched.
 *  - **Using it.** Without internet the greeting and the confirmation of an offline car command are made only of cached
 *    phrases ([speakGreeting], [speakConfirmation]). A confirmation says "done" only when the car read the new state back.
 *    With nothing suitable cached, one short line is said by Android's own speech engine where the head unit has one.
 *  - **Never kept:** anything the driver said, anything with a digit, an address, an e-mail or a web address in it, or
 *    any sentence that is not a catalog phrase (see [PhrasePrivacy]).
 *
 * Switched off in Settings it neither fills nor plays; "Clear cached phrases" deletes every clip.
 */
@Singleton
class OfflinePhrases @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: PreferencesRepository,
    private val credentials: SecureCredentials,
    private val tts: TextToSpeechEngine,
    private val calls: PhoneCallMonitor,
) {
    private val store = PhraseCacheStore(File(context.filesDir, "phrase-cache"))
    private val voiceStore = VoiceCacheStore(File(context.filesDir, "voice-cache"))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val playLock = Mutex()
    private var prewarmJob: Job? = null
    @Volatile private var lastPrewarmAtMs = 0L

    /** Whether something else needs the car's attention (a conversation, an offline command): no fetching meanwhile. */
    @Volatile var busy: () -> Boolean = { false }

    suspend fun enabled(): Boolean = preferences.phraseCacheEnabled.first()

    fun stats(): PhraseCacheStore.Stats = store.stats()

    fun clear() {
        store.clear()
        AppLogger.log(TAG, "Cached phrases cleared")
    }

    suspend fun voiceCacheEnabled(): Boolean = preferences.voiceCacheEnabled.first()

    fun voiceStats(): VoiceCacheStore.Stats = voiceStore.stats()

    fun clearVoiceCache() {
        voiceStore.clear()
        AppLogger.log(TAG, "Cached voice answers cleared")
    }

    /**
     * Song PLUS 1.7.12: a general answer has been heard in full online. If the question and the answer are both safe to
     * keep (VoicePrivacy), its audio is kept so the same question is answered in the assistant's own voice offline.
     * [personal] are the driver's own terms (names, remembered facts) that must never end up in a kept clip. Never throws.
     */
    fun captureAnswerFromLive(question: String, answer: String, pcm: ByteArray, personal: Collection<String>) {
        if (pcm.isEmpty() || question.isBlank() || answer.isBlank()) return
        scope.launch {
            try {
                if (!voiceCacheEnabled()) return@launch
                val language = language()
                val voice = voice()
                if (voiceStore.put(question, answer, language, voice, PcmTrim.trimSilence(pcm), System.currentTimeMillis(), personal)) {
                    AppLogger.log(TAG, "Kept a general answer for offline use (${language.name}, $voice)")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.log(TAG, "Could not keep an answer: $e")
            }
        }
    }

    /**
     * Offline: if a general question close to [question] was answered before and is still cached, replay Gemini's own
     * voice for it. Returns the answer text when something was played, or null when nothing matched. Never sends anything
     * to the car.
     */
    suspend fun answerFromCache(question: String, speaker: VoiceSpeaker = VoiceSpeaker.CAR): String? = withContext(Dispatchers.IO) {
        if (!voiceCacheEnabled() || question.isBlank() || calls.inCall()) return@withContext null
        val language = language()
        val voice = voice()
        val hit = voiceStore.findByQuestion(question, language, voice, System.currentTimeMillis()) ?: return@withContext null
        AppLogger.log(TAG, "Offline answer from the voice cache: \"${hit.first.answer}\"")
        if (playRaw(hit.second, speaker)) hit.first.answer else null
    }

    private suspend fun language(): LineLanguage = LineLanguages.resolve(
        preferences.assistantLanguage.first(),
        preferences.arabicDialect.first(),
        AppLanguage.locale(context).language,
    )

    private suspend fun voice(): String = AssistantVoices.valid(preferences.assistantVoice.first()) ?: AssistantVoices.DEFAULT

    /**
     * A reply of the conversation has been heard in full: if it is one of the catalog's phrases word for word, its audio
     * is kept. [pcm] is the reply's audio as received (24 kHz mono 16-bit). Never throws; anything else is ignored.
     */
    fun captureFromLive(transcript: String, pcm: ByteArray) {
        if (pcm.isEmpty() || transcript.isBlank()) return
        val (phrase, language) = PhrasePrivacy.matchAnyLanguage(transcript) ?: return
        scope.launch {
            try {
                if (!enabled()) return@launch
                val voice = voice()
                if (store.put(phrase.id, language, voice, phrase.text(language), PcmTrim.trimSilence(pcm), System.currentTimeMillis())) {
                    AppLogger.log(TAG, "Kept \"${phrase.id}\" (${language.name}, $voice) from the conversation")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.log(TAG, "Could not keep a phrase: $e")
            }
        }
    }

    /**
     * The greeting without internet: an opener and a closer from the cache, in the assistant's voice. Returns true when
     * something was said. Never sends anything to the car.
     */
    suspend fun speakGreeting(hour: Int, back: Boolean, speaker: VoiceSpeaker): Boolean = withContext(Dispatchers.IO) {
        if (!enabled()) return@withContext false
        val language = language()
        val voice = voice()
        val now = System.currentTimeMillis()
        val lines = OfflineLines.greeting(hour, back, { store.has(it.id, language, voice, now) }, Random.Default)
        if (lines.isEmpty()) {
            val wanted = OfflineLines.greeting(hour, back, { true }, Random.Default)
            wanted.forEach { store.want(it.id, language) }
            AppLogger.log(TAG, "No greeting phrase is cached yet (${language.name}, $voice)")
            return@withContext fallback(wanted.firstOrNull()?.text(language), language)
        }
        AppLogger.log(TAG, "Offline greeting from the cache: ${lines.joinToString { it.id }}")
        play(lines, language, voice, speaker)
    }

    /** Says [kinds]' first cached phrase (most specific first); with none cached, a short fallback line. */
    suspend fun speakKinds(kinds: List<PhraseKind>, speaker: VoiceSpeaker = VoiceSpeaker.CAR): Boolean = withContext(Dispatchers.IO) {
        if (!enabled() || kinds.isEmpty()) return@withContext false
        val language = language()
        val voice = voice()
        val now = System.currentTimeMillis()
        val phrase = OfflineLines.pick(kinds, { store.has(it.id, language, voice, now) }, Random.Default)
        if (phrase == null) {
            kinds.forEach { kind -> PhraseCatalog.ofKind(kind).firstOrNull()?.let { store.want(it.id, language) } }
            // The fallback says the general line (the last kind: "done", "sent", "didn't work"), never a specific claim.
            return@withContext fallback(PhraseCatalog.ofKind(kinds.last()).firstOrNull()?.text(language), language)
        }
        play(listOf(phrase), language, voice, speaker)
    }

    /** The spoken confirmation of an offline car command (see [OfflineLines.confirmationKinds]). */
    suspend fun speakConfirmation(actions: List<Pair<String, String>>, ok: Boolean, readBack: Boolean): Boolean {
        val result = when {
            !ok -> OfflineLines.Result.FAILED
            readBack -> OfflineLines.Result.CONFIRMED
            else -> OfflineLines.Result.SENT
        }
        return speakKinds(OfflineLines.confirmationKinds(actions, result))
    }

    private suspend fun fallback(text: String?, language: LineLanguage): Boolean {
        if (text == null || calls.inCall()) return false
        return try {
            if (!tts.canSpeak()) return false
            AppLogger.log(TAG, "Nothing suitable is cached — the short line is said by the speech engine")
            tts.speak(text, assistantLanguageOf(language))
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    private fun assistantLanguageOf(language: LineLanguage): AssistantLanguage = when (language) {
        LineLanguage.FRENCH -> AssistantLanguage.FRENCH
        LineLanguage.ARABIC, LineLanguage.TUNISIAN -> AssistantLanguage.ARABIC
        LineLanguage.ENGLISH -> AssistantLanguage.ENGLISH
    }

    /** Plays [phrases] one after another with a short pause, on the same speakers as the assistant's voice. */
    private suspend fun play(phrases: List<Phrase>, language: LineLanguage, voice: String, speaker: VoiceSpeaker): Boolean = playLock.withLock {
        val now = System.currentTimeMillis()
        val clips = phrases.mapNotNull { store.get(it.id, language, voice, now)?.second }
        if (clips.isEmpty()) return@withLock false
        val gap = ByteArray(SAMPLE_RATE * 2 * GAP_MS / 1000)
        val all = clips.flatMapIndexed { i, c -> if (i == 0) listOf(c) else listOf(gap, c) }
        val pcm = ByteArray(all.sumOf { it.size }).also { out ->
            var at = 0
            all.forEach { System.arraycopy(it, 0, out, at, it.size); at += it.size }
        }
        if (calls.inCall()) {
            AppLogger.log(TAG, "A phone call is going on — the phrase is not said")
            return@withLock false
        }
        val onVoiceChannel = VoiceChannel.isAvailable(context) && preferences.voiceChannelEnabled.first()
        withContext(Dispatchers.IO) {
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    if (onVoiceChannel) VoiceChannel.attributes(speaker)
                    else AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
                )
                .setAudioFormat(AudioFormat.Builder().setSampleRate(SAMPLE_RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(pcm.size)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            try {
                track.write(pcm, 0, pcm.size)
                track.play()
                val endsAt = SystemClock.elapsedRealtime() + pcm.size * 1000L / (SAMPLE_RATE * 2) + TAIL_MS
                // A call that starts meanwhile stops it at once.
                while (SystemClock.elapsedRealtime() < endsAt) {
                    if (calls.inCall()) {
                        AppLogger.log(TAG, "A phone call started — the phrase is stopped")
                        break
                    }
                    delay(100)
                }
            } finally {
                runCatching { track.stop() }
                track.release()
            }
        }
        true
    }

    /** Plays one ready PCM clip (24 kHz mono 16-bit) on the same speakers as the assistant's voice. A call stops it. */
    /** Song PLUS 1.7.13: plays one prepared intercom clip (24 kHz mono 16-bit) in the cabin, at [volumePercent] (10..100). */
    suspend fun playClip(pcm: ByteArray, speaker: VoiceSpeaker = VoiceSpeaker.CAR, volumePercent: Int = 100): Boolean =
        playRaw(pcm, speaker, volumePercent)

    private suspend fun playRaw(pcm: ByteArray, speaker: VoiceSpeaker, volumePercent: Int = 100): Boolean = playLock.withLock {
        if (pcm.isEmpty() || calls.inCall()) return@withLock false
        val onVoiceChannel = VoiceChannel.isAvailable(context) && preferences.voiceChannelEnabled.first()
        withContext(Dispatchers.IO) {
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    if (onVoiceChannel) VoiceChannel.attributes(speaker)
                    else AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
                )
                .setAudioFormat(AudioFormat.Builder().setSampleRate(SAMPLE_RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(pcm.size)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            try {
                runCatching { track.setVolume((volumePercent.coerceIn(0, 100)) / 100f) }
                track.write(pcm, 0, pcm.size)
                track.play()
                val endsAt = SystemClock.elapsedRealtime() + pcm.size * 1000L / (SAMPLE_RATE * 2) + TAIL_MS
                while (SystemClock.elapsedRealtime() < endsAt) {
                    if (calls.inCall()) {
                        AppLogger.log(TAG, "A phone call started — the answer is stopped")
                        break
                    }
                    delay(100)
                }
            } finally {
                runCatching { track.stop() }
                track.release()
            }
        }
        true
    }

    /**
     * Fetches missing phrases in the background, when it is worth it: the cache is on, there is a key, the car is online
     * and idle and no call is going on. On Wi-Fi every missing phrase of the assistant's language and voice is fetched (at
     * most every few hours); otherwise only the ones found missing while offline. Fire and forget.
     */
    fun prewarmSoon(delayMs: Long = PREWARM_DELAY_MS) {
        if (prewarmJob?.isActive == true) return
        prewarmJob = scope.launch {
            try {
                delay(delayMs)
                prewarm()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.log(TAG, "Fetching phrases stopped: $e")
            }
        }
    }

    private suspend fun prewarm() {
        if (!enabled() || busy() || calls.inCall() || !NetworkState.isOnline(context)) return
        val apiKey = credentials.getApiKey()?.takeIf { it.isNotBlank() } ?: return
        val language = language()
        val voice = voice()
        val now = System.currentTimeMillis()
        val wifi = onWifi()
        val due = SystemClock.elapsedRealtime() - lastPrewarmAtMs > PREWARM_EVERY_MS || lastPrewarmAtMs == 0L
        val todo = if (wifi && due) {
            (store.wanted(language) + store.missing(language, voice, now)).distinctBy { it.id }
        } else {
            store.wanted(language).take(METERED_MAX).filter { !store.has(it.id, language, voice, now) }
        }
        if (todo.isEmpty()) return
        lastPrewarmAtMs = SystemClock.elapsedRealtime()
        AppLogger.log(TAG, "Fetching ${todo.size} phrase(s) for offline use (${language.name}, $voice, ${if (wifi) "Wi-Fi" else "other connection"})")
        PhraseFetcher().fetch(
            apiKey = apiKey,
            model = LIVE_MODEL_NAME,
            voice = voice,
            phrases = todo.map { it to language },
            stop = { busy() || calls.inCall() },
            keep = { phrase, lang, pcm -> store.put(phrase.id, lang, voice, phrase.text(lang), pcm, System.currentTimeMillis()) },
        )
    }

    /** Stops a fetch that is under way (a conversation is starting). */
    fun stopPrewarm() {
        prewarmJob?.cancel()
        prewarmJob = null
    }

    private fun onWifi(): Boolean = try {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val caps = manager?.activeNetwork?.let { manager.getNetworkCapabilities(it) }
        caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
    } catch (e: Exception) {
        false
    }

    companion object {
        const val GAP_MS = 280
        const val TAIL_MS = 400L
        const val PREWARM_DELAY_MS = 20_000L
        const val PREWARM_EVERY_MS = 6 * 3_600_000L
        /** On a connection that is not Wi-Fi, at most this many phrases at a time. */
        const val METERED_MAX = 3
    }
}
