package com.bydassistantng.phrases

import com.bydassistantng.greeting.LineLanguage
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/**
 * Song PLUS 1.7.11: the offline phrase cache on the car's own storage — each clip as Gemini spoke it (24 kHz mono 16-bit
 * PCM), with its text, language and voice. Plain files under the app's private folder; nothing leaves the car.
 *
 * Bounded twice: by size ([maxBytes], the least recently used clips go first) and by age ([maxAgeMs], so a clip is
 * fetched again now and then and follows the voice as Gemini's voices change). Only catalog phrases that pass
 * [PhrasePrivacy] are accepted. No Android here, so it is unit-tested on its own.
 */
class PhraseCacheStore(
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
        val text: String,
        val file: String,
        val bytes: Int,
        val createdAt: Long,
        val lastUsedAt: Long,
    )

    @Serializable
    private data class Index(val entries: List<Entry> = emptyList(), val wanted: List<String> = emptyList())

    private val json = Json { ignoreUnknownKeys = true }
    private val indexFile = File(dir, "index.json")
    private var index: Index? = null

    data class Stats(val clips: Int, val bytes: Long)

    @Synchronized
    fun stats(): Stats = load().let { i -> Stats(i.entries.size, i.entries.sumOf { it.bytes.toLong() }) }

    /** The clip for [id] in [language] and [voice], or null; a clip found is marked as used. Expired clips are removed. */
    @Synchronized
    fun get(id: String, language: LineLanguage, voice: String, now: Long): Pair<Entry, ByteArray>? {
        dropExpired(now)
        val i = load()
        val entry = i.entries.firstOrNull { it.id == id && it.language == language.name && it.voice == voice } ?: return null
        val pcm = try {
            File(dir, entry.file).readBytes()
        } catch (e: Exception) {
            null
        }
        if (pcm == null || pcm.size != entry.bytes) {
            // A clip whose file is gone or damaged is forgotten, and fetched again later.
            save(i.copy(entries = i.entries - entry))
            return null
        }
        save(i.copy(entries = i.entries.map { if (it === entry) it.copy(lastUsedAt = now) else it }))
        return entry to pcm
    }

    @Synchronized
    fun has(id: String, language: LineLanguage, voice: String, now: Long): Boolean {
        dropExpired(now)
        return load().entries.any { it.id == id && it.language == language.name && it.voice == voice }
    }

    /**
     * Keeps [pcm] as phrase [id] in [language] and [voice]. Refused (false) when [id] is not a catalog phrase, [text] is
     * not that phrase's words in [language], the words are not safe to keep, or the clip is empty or too long.
     */
    @Synchronized
    fun put(id: String, language: LineLanguage, voice: String, text: String, pcm: ByteArray, now: Long): Boolean {
        val phrase = PhraseCatalog.byId(id) ?: return false
        if (phrase.text(language) != text || !PhrasePrivacy.isSafe(text)) return false
        if (pcm.isEmpty() || pcm.size > maxClipBytes || pcm.size % 2 != 0) return false
        if (voice.isBlank() || !voice.all { it.isLetterOrDigit() || it == '-' || it == '_' }) return false
        dir.mkdirs()
        val name = "clip-" + sha1("$id|${language.name}|$voice") + ".pcm"
        try {
            File(dir, name).writeBytes(pcm)
        } catch (e: Exception) {
            return false
        }
        val i = load()
        val kept = i.entries.filterNot { it.id == id && it.language == language.name && it.voice == voice }
        val entry = Entry(id, language.name, voice, text, name, pcm.size, now, now)
        val key = wantedKey(id, language)
        save(Index(evict(kept + entry), i.wanted - key))
        return true
    }

    /** The catalog phrases in [language] and [voice] that are not cached (or have expired). */
    @Synchronized
    fun missing(language: LineLanguage, voice: String, now: Long): List<Phrase> {
        dropExpired(now)
        val have = load().entries.filter { it.language == language.name && it.voice == voice }.map { it.id }.toSet()
        return PhraseCatalog.ALL.filter { it.id !in have }
    }

    /** A phrase that was needed offline and was not there: it is fetched first at the next chance. */
    @Synchronized
    fun want(id: String, language: LineLanguage) {
        if (PhraseCatalog.byId(id) == null) return
        val i = load()
        val key = wantedKey(id, language)
        if (key !in i.wanted) save(i.copy(wanted = (i.wanted + key).takeLast(MAX_WANTED)))
    }

    /** The phrases wanted in [language], oldest first. */
    @Synchronized
    fun wanted(language: LineLanguage): List<Phrase> = load().wanted
        .mapNotNull { k -> k.split('|').takeIf { it.size == 2 && it[1] == language.name }?.let { PhraseCatalog.byId(it[0]) } }

    /** Forgets every clip (the "Clear cached phrases" button). */
    @Synchronized
    fun clear() {
        dir.listFiles()?.forEach { runCatching { it.delete() } }
        index = Index()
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
            // The cache is a nicety: a write that fails only means a clip is fetched again later.
        }
    }

    private fun wantedKey(id: String, language: LineLanguage) = "$id|${language.name}"

    private fun sha1(s: String): String = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        /** About ten minutes of speech in all: every phrase in two or three languages and voices. */
        const val DEFAULT_MAX_BYTES = 8L * 1024 * 1024
        const val DEFAULT_MAX_AGE_MS = 60L * 24 * 3_600_000L

        /** Ten seconds of 24 kHz mono 16-bit: no phrase is that long. */
        const val MAX_CLIP_BYTES = 10 * 48_000
        const val MAX_WANTED = 40

        /** A clip "from the future" beyond this (a clock that jumped back) is treated as expired. */
        const val CLOCK_SLACK_MS = 24 * 3_600_000L
    }
}
