package com.bydassistantng.intercom

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OutsideClipGuardTest {
    @Test
    fun theHoldCapIsTheClipPlusAMarginButNeverPastTheHardLimit() {
        assertEquals(OutsideClipGuard.MARGIN_MS, OutsideClipGuard.holdCapMs(0))
        assertEquals(2_000L + OutsideClipGuard.MARGIN_MS, OutsideClipGuard.holdCapMs(2_000))
        // A clip longer than the hard limit is still capped at the limit.
        assertEquals(OutsideClipGuard.MAX_HOLD_MS, OutsideClipGuard.holdCapMs(120_000))
        assertEquals(OutsideClipGuard.MARGIN_MS, OutsideClipGuard.holdCapMs(-10))
    }
}

/** Records what the orchestration did to the exterior speaker, so the safeguards can be checked without a car. */
private class FakeSink(
    override val availableOnThisCar: Boolean = true,
    private val openSucceeds: Boolean = true,
    private val throwOnPlay: Throwable? = null,
) : ExteriorClipSink {
    var opens = 0
    var plays = 0
    var closes = 0
    var lastCapMs = -1L
    var lastVolume = -1

    override suspend fun open(): Boolean {
        opens++
        return openSucceeds
    }

    override suspend fun play(pcm: ByteArray, volumePercent: Int, holdCapMs: Long) {
        plays++
        lastCapMs = holdCapMs
        lastVolume = volumePercent
        throwOnPlay?.let { throw it }
    }

    override fun close() {
        closes++
    }
}

class OutsideClipPlaybackTest {
    private val pcm = ByteArray(24_000 * 2) // one second

    @Test
    fun aParkedCarPlaysOutsideAndTheSpeakerIsRestoredOnce() = runBlocking {
        val sink = FakeSink()
        val result = OutsideClipPlayback.run(sink, parked = true, pcm = pcm, clipDurationMs = 1_000, volumePercent = 60)
        assertTrue(result is OutsideClipResult.Played)
        assertEquals(1, sink.opens)
        assertEquals(1, sink.plays)
        assertEquals(1, sink.closes) // auto-restore on normal finish
        assertEquals(60, sink.lastVolume)
        assertEquals(OutsideClipGuard.holdCapMs(1_000), sink.lastCapMs)
    }

    @Test
    fun aMovingCarIsRefusedAndTheSpeakerIsNeverTouched() = runBlocking {
        val sink = FakeSink()
        val result = OutsideClipPlayback.run(sink, parked = false, pcm = pcm, clipDurationMs = 1_000, volumePercent = 60)
        assertTrue(result is OutsideClipResult.Refused)
        assertEquals(OutsideClipPlayback.REASON_NOT_PARKED, (result as OutsideClipResult.Refused).reason)
        assertEquals(0, sink.opens)
        assertEquals(0, sink.closes)
    }

    @Test
    fun anUnknownParkedStateIsTreatedAsMovingAndRefused() = runBlocking {
        val sink = FakeSink()
        val result = OutsideClipPlayback.run(sink, parked = null, pcm = pcm, clipDurationMs = 1_000, volumePercent = 60)
        assertTrue(result is OutsideClipResult.Refused)
        assertEquals(0, sink.opens)
    }

    @Test
    fun aCarWithoutTheExteriorFeatureIsRefusedBeforeAnythingIsSwitchedOn() = runBlocking {
        val sink = FakeSink(availableOnThisCar = false)
        val result = OutsideClipPlayback.run(sink, parked = true, pcm = pcm, clipDurationMs = 1_000, volumePercent = 60)
        assertTrue(result is OutsideClipResult.Refused)
        assertEquals(OutsideClipPlayback.REASON_NOT_AVAILABLE, (result as OutsideClipResult.Refused).reason)
        assertEquals(0, sink.opens)
        assertEquals(0, sink.closes)
    }

    @Test
    fun whenTheSwitchCannotBeAcquiredNothingIsLeftOn() = runBlocking {
        val sink = FakeSink(openSucceeds = false)
        val result = OutsideClipPlayback.run(sink, parked = true, pcm = pcm, clipDurationMs = 1_000, volumePercent = 60)
        assertTrue(result is OutsideClipResult.Refused)
        assertEquals(OutsideClipPlayback.REASON_COULD_NOT_OPEN, (result as OutsideClipResult.Refused).reason)
        assertEquals(1, sink.opens)
        // open() reported it left nothing on, so close() is not needed.
        assertEquals(0, sink.closes)
    }

    @Test
    fun theSpeakerIsRestoredEvenWhenPlaybackFailsOrTimesOut() = runBlocking {
        val sink = FakeSink(throwOnPlay = RuntimeException("timeout/error while playing"))
        var threw = false
        try {
            OutsideClipPlayback.run(sink, parked = true, pcm = pcm, clipDurationMs = 1_000, volumePercent = 60)
        } catch (e: RuntimeException) {
            threw = true
        }
        assertTrue(threw)
        assertEquals(1, sink.opens)
        assertEquals(1, sink.closes) // auto-restore on error/timeout via finally
    }

    @Test
    fun anEmptyClipIsRefused() = runBlocking {
        val sink = FakeSink()
        val result = OutsideClipPlayback.run(sink, parked = true, pcm = ByteArray(0), clipDurationMs = 0, volumePercent = 60)
        assertTrue(result is OutsideClipResult.Refused)
        assertEquals(0, sink.opens)
    }
}
