package com.bydassistantng.phrases

import android.util.Base64
import com.bydassistantng.gemini.GeminiContent
import com.bydassistantng.gemini.GeminiLiveClient
import com.bydassistantng.gemini.GeminiPart
import com.bydassistantng.gemini.LiveEvent
import com.bydassistantng.greeting.LineLanguage
import com.bydassistantng.util.AppLogger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream

private const val TAG = "PhraseFetcher"

/**
 * Song PLUS 1.7.11: has Gemini say catalog phrases, in the assistant's own voice, so that they can be kept for when
 * there is no internet. A session of its own (never the conversation's), opened only while nothing else is going on,
 * with no tools at all: it can say words and nothing else. A recording whose transcript is not the phrase is thrown away.
 */
class PhraseFetcher(private val newClient: () -> GeminiLiveClient = { GeminiLiveClient() }) {

    /** One phrase spoken: the audio, and what the server heard itself say. */
    class Spoken(val pcm: ByteArray, val transcript: String)

    /**
     * Speaks each of [phrases] on one session and hands every good recording to [keep]. Stops early when [stop] says so
     * (a conversation started, a call came in). Returns how many were kept.
     */
    suspend fun fetch(
        apiKey: String,
        model: String,
        voice: String,
        phrases: List<Pair<Phrase, LineLanguage>>,
        stop: () -> Boolean,
        keep: (Phrase, LineLanguage, ByteArray) -> Boolean,
    ): Int {
        if (phrases.isEmpty()) return 0
        val client = newClient()
        val instruction = GeminiContent(parts = listOf(GeminiPart(text = INSTRUCTION)))
        if (!client.connectAndSetup(apiKey, model, instruction, null, voice, SETUP_TIMEOUT_MS)) {
            AppLogger.log(TAG, "Could not open a session to fetch phrases")
            client.close()
            return 0
        }
        var kept = 0
        try {
            coroutineScope {
                val events = Channel<LiveEvent>(Channel.UNLIMITED)
                val collector = launch(start = CoroutineStart.UNDISPATCHED) { client.eventFlow.collect { events.trySend(it) } }
                try {
                    for ((phrase, language) in phrases) {
                        if (stop() || !client.isOpen) break
                        val text = phrase.text(language)
                        while (events.tryReceive().isSuccess) Unit // nothing left over from the last one
                        client.sendText(text)
                        val spoken = withTimeoutOrNull(PHRASE_TIMEOUT_MS) { collectTurn(events) }
                        if (spoken == null) {
                            AppLogger.log(TAG, "No complete answer for ${phrase.id} (${language.name})")
                            continue
                        }
                        val close = PhrasePrivacy.closeness(text, spoken.transcript)
                        if (close < MIN_CLOSENESS || spoken.pcm.size < MIN_PCM_BYTES) {
                            AppLogger.log(TAG, "Recording of ${phrase.id} (${language.name}) not kept: closeness ${"%.2f".format(close)}, ${spoken.pcm.size} bytes")
                            continue
                        }
                        if (keep(phrase, language, PcmTrim.trimSilence(spoken.pcm))) kept++
                    }
                } finally {
                    collector.cancel()
                }
            }
        } finally {
            client.close()
        }
        AppLogger.log(TAG, "Kept $kept of ${phrases.size} phrases")
        return kept
    }

    private suspend fun collectTurn(events: Channel<LiveEvent>): Spoken? {
        val audio = ByteArrayOutputStream()
        val transcript = StringBuilder()
        for (event in events) {
            when (event) {
                is LiveEvent.Audio -> audio.write(Base64.decode(event.pcmBase64, Base64.NO_WRAP))
                is LiveEvent.OutputTranscript -> transcript.append(event.text)
                LiveEvent.TurnComplete -> return Spoken(audio.toByteArray(), transcript.toString())
                is LiveEvent.Failed, is LiveEvent.Closed, LiveEvent.Interrupted -> return null
                else -> Unit
            }
            if (audio.size() > PhraseCacheStore.MAX_CLIP_BYTES) return null
        }
        return null
    }

    companion object {
        const val SETUP_TIMEOUT_MS = 6_000L
        const val PHRASE_TIMEOUT_MS = 15_000L
        const val MIN_CLOSENESS = 0.75
        /** A quarter of a second: anything shorter is not the phrase. */
        const val MIN_PCM_BYTES = 12_000

        internal const val INSTRUCTION =
            "You record short phrases for a friendly in-car voice assistant. Every message you receive is one phrase to say " +
                "aloud. Say exactly that phrase, word for word, in the language it is written in (Tunisian Arabic stays Tunisian " +
                "Derja), warmly and naturally, the way a kind friend would say it, at a relaxed pace. Then stop. Do not add " +
                "anything, do not answer it, do not translate it, do not comment on it."
    }
}

/** Trims the near-silence at both ends of a clip, so that cached phrases follow one another naturally. Pure. */
object PcmTrim {
    private const val THRESHOLD = 300 // of 32767
    private const val KEEP_FRAMES = 2_400 // 100 ms kept on each side

    fun trimSilence(pcm: ByteArray): ByteArray {
        val frames = pcm.size / 2
        if (frames == 0) return pcm
        fun sample(i: Int): Int = (pcm[2 * i].toInt() and 0xFF) or (pcm[2 * i + 1].toInt() shl 8)
        var first = 0
        while (first < frames && kotlin.math.abs(sample(first)) < THRESHOLD) first++
        if (first == frames) return pcm // all quiet: leave it as it is (the caller's checks decide)
        var last = frames - 1
        while (last > first && kotlin.math.abs(sample(last)) < THRESHOLD) last--
        val from = (first - KEEP_FRAMES).coerceAtLeast(0)
        val to = (last + KEEP_FRAMES).coerceAtMost(frames - 1)
        return pcm.copyOfRange(from * 2, (to + 1) * 2)
    }
}
