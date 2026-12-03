package com.bydassistantng.intercom

import java.io.File

/**
 * Song PLUS 1.7.13: where the prepared intercom clips live and how one is found by its id.
 *
 * A clip is 24 kHz mono 16-bit little-endian PCM in a file named `<id>.pcm` in [dir] (the apps private
 * `files/intercom` folder). The server/agent side places the prepared clip there and then broadcasts its id to
 * [IntercomReceiver]; nothing about a clip ever leaves the car. Ids are restricted to a safe character set so a
 * broadcast can never point the app at a file outside this folder.
 */
class IntercomClips(private val dir: File) {
    /** The raw PCM of the clip named [id], or null when the id is unsafe or no such clip is on disk. */
    fun pcm(id: String): ByteArray? {
        val file = fileFor(id) ?: return null
        return try {
            if (file.isFile) file.readBytes().takeIf { it.isNotEmpty() && it.size % 2 == 0 } else null
        } catch (e: Exception) {
            null
        }
    }

    /** The file a clip id maps to, or null when the id is not a safe clip name. */
    fun fileFor(id: String): File? {
        if (!isSafeId(id)) return null
        return File(dir, "$id.pcm")
    }

    companion object {
        const val SAMPLE_RATE = 24_000
        private const val BYTES_PER_SECOND = SAMPLE_RATE * 2 // mono 16-bit

        /** The playing length of a 24 kHz mono 16-bit clip of [bytes] bytes, in milliseconds. */
        fun durationMs(bytes: Int): Long = bytes.toLong() * 1000L / BYTES_PER_SECOND

        /** Only letters, digits, dash and underscore: no path separators, no dots, so no escaping [dir]. */
        fun isSafeId(id: String): Boolean =
            id.isNotEmpty() && id.length <= 128 && id.all { it.isLetterOrDigit() || it.code == 45 || it.code == 95 } // 45=dash 95=underscore
    }
}
