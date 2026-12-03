package com.bydassistantng.phrases

import com.bydassistantng.greeting.LineLanguage
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/**
 * Song PLUS 1.7.12: the *dynamic* offline voice cache. Beyond the fixed phrase cache, this keeps the real audio of the
 * general answers the assistant actually speaks (24 kHz mono 16-bit PCM), keyed by the answer itself (its normalized
 * text, language and voice) and found again by the question that was asked. Plain files in the app's private folder;
 * nothing leaves the car. No Android here, so it is unit-tested on its own.
 *
 * Bounded three ways: by size ([maxBytes], least-recently-used first), by age ([maxAgeMs], so the voice stays current),
 * and per clip ([maxClipBytes]). Only answers that pass [VoicePrivacy] are accepted, so nothing personal is ever kept.
 * Several phrasings of the same question are remembered against the one answer, up to [MAX_QUESTIONS].
 */
class VoiceCacheStore(
    private val dir: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
    private val maxClipBytes: Int = MAX_CLIP_BYTES,
) {
    @Serializable
    data class Entry(
        val id: String,
        val language: String,
        val voice: String,
        val answer: String,
        val questions: List<String>,
        val file: String,
        val bytes: Int,
        val createdAt: Long,
        val lastUsedAt: Long,
    )

    @Serializable
    private data class Index(val entries: List<Entry> = emptyList())

    private val json = Json { ignoreUnknownKeys = true }
    private val indexFile = File(dir, "index.json")
    private var index: Index? = null

    data class Stats(val clips: Int, val bytes: Long)

    @Synchronized
    fun stats(): Stats = load().let { i -> Stats(i.entries.size, i.entries.sumOf { it.bytes.toLong() }) }

    /**
     * Keeps [pcm] as the spoken answer [answer] to the question [question] in [language] and [voice]. Refused (false)
     * when the pair is not safe to keep ([VoicePrivacy.isCacheable]) or the clip is empty or too long. The same answer
     * asked a different way adds the new phrasing to the one clip rather than keeping it twice.
     */
    @Synchronized
    fun put(
        question: String,
        answer: String,
        language: LineLanguage,
        voice: String,
        pcm: ByteArray,
        now: Long,
        personal: Collection<String> = emptyList(),
    ): Boolean {
        if (!VoicePrivacy.isCacheable(question, answer, personal)) return false
        if (pcm.isEmpty() || pcm.size > maxClipBytes || pcm.size % 2 != 0) return false
        if (voice.isBlank() || !voice.all { it.isLetterOrDigit() || it == '-' || it == '_' }) return false
        val qKey = VoicePrivacy.questionKey(question)
        if (qKey.isEmpty()) return false
        dropExpired(now)
        val i = load()
        val id = sha1(VoicePrivacy.answerKey(answer, language.name, voice))
        val name = "voice-$id.pcm"
        dir.mkdirs()
        val existing = i.entries.firstOrNull { it.id == id }
        if (existing != null) {
            // Same answer already kept: remember this phrasing too, mark it fresh, and reuse the clip on disk.
            val questions = (listOf(qKey) + existing.questions).distinct().take(MAX_QUESTIONS)
            if (!File(dir, existing.file).exists()) {
                try {
                    File(dir, name).writeBytes(pcm)
                } catch (e: Exception) {
                    return false
                }
            }
            val updated = existing.copy(questions = questions, lastUsedAt = now)
            save(Index(evict(i.entries.map { if (it.id == id) updated else it })))
            return true
        }
        try {
            File(dir, name).writeBytes(pcm)
        } catch (e: Exception) {
            return false
        }
        val entry = Entry(id, language.name, voice, answer.trim(), listOf(qKey), name, pcm.size, now, now)
        save(Index(evict(i.entries + entry)))
        return true
    }

    /**
     * The spoken answer whose question best matches [question] in [language] and [voice], or null. A match is marked as
     * used (so it survives eviction), and a clip whose file has vanished is forgotten.
     */
    @Synchronized
    fun findByQuestion(question: String, language: LineLanguage, voice: String, now: Long): Pair<Entry, ByteArray>? {
        dropExpired(now)
        val i = load()
        val candidate = i.entries
            .filter { it.language == language.name && it.voice == voice }
            .firstOrNull { e -> e.questions.any { VoicePrivacy.matches(it, question) } }
            ?: return null
        val pcm = try {
            File(dir, candidate.file).readBytes()
        } catch (e: Exception) {
            null
        }
        if (pcm == null || pcm.size != candidate.bytes) {
            save(i.copy(entries = i.entries - candidate))
            return null
        }
        save(i.copy(entries = i.entries.map { if (it.id == candidate.id) it.copy(lastUsedAt = now) else it }))
        return candidate to pcm
    }

    /** Forgets every clip (the "Clear cached voice" button). */
    @Synchronized
    fun clear() {
        dir.listFiles()?.forEach { runCatching { it.delete() } }
        index = Index()
        runCatching { indexFile.delete() }
    }

    private fun evict(entries: List<Entry>): List<Entry> {
        var kept = entries.sortedByDescending { it.lastUsedAt }
        while (kept.sumOf { it.bytes.toLong() } > maxBytes && kept.size > 1) {
            val gone = kept.last()
            runCatching { File(dir, gone.file).delete() }
            kept = kept.dropLast(1)
        }
        return kept
    }

    private fun dropExpired(now: Long) {
        val i = load()
        val (old, fresh) = i.entries.partition { now - it.createdAt > maxAgeMs || it.createdAt > now + CLOCK_SLACK_MS }
        if (old.isEmpty()) return
        old.forEach { runCatching { File(dir, it.file).delete() } }
        save(i.copy(entries = fresh))
    }

    private fun load(): Index {
        index?.let { return it }
        val loaded = try {
            if (indexFile.exists()) json.decodeFromString(Index.serializer(), indexFile.readText()) else Index()
        } catch (e: Exception) {
            Index()
        }
        index = loaded
        return loaded
    }

    private fun save(i: Index) {
        index = i
        try {
            dir.mkdirs()
            val tmp = File(dir, "index.json.tmp")
            tmp.writeText(json.encodeToString(Index.serializer(), i))
            if (!tmp.renameTo(indexFile)) {
                indexFile.writeText(json.encodeToString(Index.serializer(), i))
                tmp.delete()
            }
        } catch (e: Exception) {
            // A nicety: a write that fails only means an answer is spoken by the flat voice once more.
        }
    }

    private fun sha1(s: String): String = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        /** About sixteen short answers' worth; the LRU keeps the ones the driver actually asks for. */
        const val DEFAULT_MAX_BYTES = 24L * 1024 * 1024
        const val DEFAULT_MAX_AGE_MS = 30L * 24 * 3_600_000L

        /** Twenty seconds of 24 kHz mono 16-bit: longer than any general answer that is kept. */
        const val MAX_CLIP_BYTES = 20 * 48_000
        const val MAX_QUESTIONS = 6

        /** A clip "from the future" beyond this (a clock that jumped back) is treated as expired. */
        const val CLOCK_SLACK_MS = 24 * 3_600_000L
    }
}
