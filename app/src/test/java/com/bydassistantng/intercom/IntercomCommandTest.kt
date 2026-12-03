package com.bydassistantng.intercom

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IntercomCommandTest {
    @Test
    fun outsideDefaultsOffSoTheContractStaysBackwardCompatible() {
        val cabin = IntercomCommand.parse(id = "hello", rawVolume = 50, duringDrive = false, outside = false)
        assertFalse(cabin.outside)
        assertTrue(cabin.isValid)
        assertEquals("hello", cabin.id)
        assertEquals(50, cabin.volumePercent)
    }

    @Test
    fun outsideFlagRoutesOutside() {
        val outside = IntercomCommand.parse(id = "warn", rawVolume = 80, duringDrive = true, outside = true)
        assertTrue(outside.outside)
        assertTrue(outside.duringDrive)
    }

    @Test
    fun volumeIsClampedIntoRange() {
        assertEquals(IntercomCommand.MIN_VOLUME, IntercomCommand.parse("c", 0, false, false).volumePercent)
        assertEquals(IntercomCommand.MIN_VOLUME, IntercomCommand.parse("c", -5, false, false).volumePercent)
        assertEquals(IntercomCommand.MAX_VOLUME, IntercomCommand.parse("c", 1000, false, false).volumePercent)
        assertEquals(55, IntercomCommand.parse("c", 55, false, false).volumePercent)
    }

    @Test
    fun aMissingVolumeBecomesTheDefault() {
        assertEquals(IntercomCommand.DEFAULT_VOLUME, IntercomCommand.parse("c", null, false, false).volumePercent)
    }

    @Test
    fun aBlankIdIsInvalidAndIgnored() {
        assertFalse(IntercomCommand.parse(id = "  ", rawVolume = 50, duringDrive = false, outside = true).isValid)
        assertFalse(IntercomCommand.parse(id = null, rawVolume = 50, duringDrive = false, outside = false).isValid)
    }

    @Test
    fun clipIdsAreSanitisedAgainstPathEscapes() {
        assertTrue(IntercomClips.isSafeId("clip_01-abc"))
        assertFalse(IntercomClips.isSafeId("../secret"))
        assertFalse(IntercomClips.isSafeId("a/b"))
        assertFalse(IntercomClips.isSafeId("a.pcm"))
        assertFalse(IntercomClips.isSafeId(""))
    }
}
