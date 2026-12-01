package com.bydassistantng.phrases

import org.junit.Assert.assertEquals
import org.junit.Test

/** Song PLUS 1.7.11: silence at both ends of a cached clip is trimmed, keeping a short margin. */
class PcmTrimTest {
    private fun clip(silentFrames: Int, loudFrames: Int): ByteArray {
        val frames = silentFrames * 2 + loudFrames
        val out = ByteArray(frames * 2)
        for (i in silentFrames until silentFrames + loudFrames) {
            out[2 * i] = 0x10
            out[2 * i + 1] = 0x20 // 0x2010 = 8208
        }
        return out
    }

    @Test
    fun longSilencesAreTrimmedToTheMargin() {
        val trimmed = PcmTrim.trimSilence(clip(silentFrames = 24_000, loudFrames = 4_800))
        assertEquals((4_800 + 2 * 2_400) * 2, trimmed.size)
    }

    @Test
    fun shortSilencesAndAllQuietClipsAreLeftAsTheyAre() {
        assertEquals(clip(1_000, 4_800).size, PcmTrim.trimSilence(clip(1_000, 4_800)).size)
        assertEquals(9_600, PcmTrim.trimSilence(ByteArray(9_600)).size)
        assertEquals(0, PcmTrim.trimSilence(ByteArray(0)).size)
    }
}
