package com.bydassistantng.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordMachineTest {
    private val on = WakeConditions(enabled = true)
    private fun machine() = WakeWordMachine(cooldownMs = 4_000, triggerGraceMs = 6_000)

    @Test
    fun offUntilSwitchedOnAndListeningOnceItIs() {
        val m = machine()
        assertEquals(WakeState.OFF, m.state)
        assertFalse(m.shouldCapture)
        assertEquals(WakeState.OFF, m.update(0, WakeConditions(enabled = false)))
        assertEquals(WakeState.LISTENING, m.update(100, on))
        assertTrue(m.shouldCapture)
        assertNull(m.reason)
        // Switched off again: the microphone is given up at once, whatever else is going on.
        assertEquals(WakeState.OFF, m.update(200, on.copy(enabled = false, assistantBusy = true)))
        assertFalse(m.shouldCapture)
    }

    @Test
    fun everyReasonToPauseClosesTheMicrophone() {
        val cases = mapOf(
            on.copy(micPermission = false) to PauseReason.NO_PERMISSION,
            on.copy(engineReady = false) to PauseReason.ENGINE,
            on.copy(screenOn = false) to PauseReason.SCREEN_OFF,
            on.copy(inCall = true) to PauseReason.PHONE_CALL,
            on.copy(assistantBusy = true) to PauseReason.ASSISTANT,
            on.copy(otherAppRecording = true) to PauseReason.OTHER_APP,
        )
        for ((conditions, reason) in cases) {
            val m = machine()
            m.update(0, on)
            assertEquals(WakeState.PAUSED, m.update(10, conditions))
            assertEquals(reason, m.reason)
            assertFalse("$reason must not capture", m.shouldCapture)
        }
    }

    @Test
    fun theMostPressingReasonIsTheOneNamed() {
        val m = machine()
        m.update(0, on.copy(screenOn = false, inCall = true, assistantBusy = true, otherAppRecording = true))
        assertEquals(PauseReason.SCREEN_OFF, m.reason)
        m.update(10, on.copy(inCall = true, assistantBusy = true, otherAppRecording = true))
        assertEquals(PauseReason.PHONE_CALL, m.reason)
        m.update(20, on.copy(assistantBusy = true, otherAppRecording = true))
        assertEquals(PauseReason.ASSISTANT, m.reason)
        m.update(30, on.copy(micPermission = false, engineReady = false, screenOn = false))
        assertEquals(PauseReason.NO_PERMISSION, m.reason)
    }

    @Test
    fun itComesBackByItselfAMomentAfterTheCauseHasGone() {
        for (reason in listOf(PauseReason.PHONE_CALL, PauseReason.ASSISTANT, PauseReason.OTHER_APP, PauseReason.SCREEN_OFF)) {
            val blocked = when (reason) {
                PauseReason.PHONE_CALL -> on.copy(inCall = true)
                PauseReason.ASSISTANT -> on.copy(assistantBusy = true)
                PauseReason.OTHER_APP -> on.copy(otherAppRecording = true)
                else -> on.copy(screenOn = false)
            }
            val settle = WakeWordMachine.settleMs(reason)
            assertTrue("$reason needs a settle time", settle >= 1_000)
            val m = machine()
            m.update(0, on)
            m.update(1_000, blocked)
            m.update(60_000, blocked)
            // The cause has gone: still paused, for the settle time counted from now, and the reason is still shown.
            assertEquals(WakeState.PAUSED, m.update(61_000, on))
            assertEquals(reason, m.reason)
            assertEquals(WakeState.PAUSED, m.update(61_000 + settle - 1, on))
            assertEquals(WakeState.LISTENING, m.update(61_000 + settle, on))
            assertNull(m.reason)
        }
    }

    @Test
    fun aCauseThatComesBackDuringTheSettleTimeStartsItAgain() {
        val m = machine()
        m.update(0, on.copy(otherAppRecording = true))
        m.update(1_000, on) // gone: settling until 3,000
        m.update(2_500, on.copy(otherAppRecording = true)) // back
        m.update(2_600, on) // gone again: settling until 4,600
        assertEquals(WakeState.PAUSED, m.update(3_100, on))
        assertEquals(WakeState.PAUSED, m.update(4_599, on))
        assertEquals(WakeState.LISTENING, m.update(4_600, on))
    }

    @Test
    fun theWordStartsTheAssistantOnceAndHandsTheMicrophoneOver() {
        val m = machine()
        m.update(0, on)
        assertTrue(m.onDetection(1_000))
        assertEquals(WakeState.TRIGGERED, m.state)
        assertFalse("the microphone is closed for the conversation", m.shouldCapture)
        assertEquals(1, m.counters.detections)
        // A second report of the same word (the detector's own echo of it) is dropped.
        assertFalse(m.onDetection(1_050))
        assertEquals(1, m.counters.detections)
        assertEquals(1, m.counters.suppressed)
        // Still triggered while the assistant connects...
        assertEquals(WakeState.TRIGGERED, m.update(1_300, on))
        // ...then paused for as long as the assistant is busy, however long that is.
        assertEquals(WakeState.PAUSED, m.update(1_600, on.copy(assistantBusy = true)))
        assertEquals(PauseReason.ASSISTANT, m.reason)
        assertEquals(WakeState.PAUSED, m.update(90_000, on.copy(assistantBusy = true)))
        // The conversation is over: listening again after the settle time, by itself.
        assertEquals(WakeState.PAUSED, m.update(91_000, on))
        assertEquals(WakeState.LISTENING, m.update(91_000 + WakeWordMachine.settleMs(PauseReason.ASSISTANT), on))
        assertTrue(m.onDetection(95_000))
        assertEquals(2, m.counters.detections)
    }

    @Test
    fun noSecondStartInsideTheCooldownWhenTheAssistantNeverTookOver() {
        val m = machine()
        m.update(0, on)
        assertTrue(m.onDetection(1_000))
        // The assistant did not start (no key, say). Nothing happens until the grace time is over...
        assertEquals(WakeState.TRIGGERED, m.update(3_000, on))
        assertEquals(WakeState.TRIGGERED, m.update(6_999, on))
        assertFalse(m.onDetection(5_000))
        // ...and then it listens again: the cooldown (4 s after the detection) is long over by then.
        assertEquals(WakeState.LISTENING, m.update(7_000, on))
        assertTrue(m.onDetection(7_100))
    }

    @Test
    fun aShortConversationIsFollowedByTheCooldown() {
        // A long cooldown, to see it on its own: the assistant took over and was done within a second.
        val m = WakeWordMachine(cooldownMs = 10_000, triggerGraceMs = 6_000)
        m.update(0, on)
        assertTrue(m.onDetection(1_000))
        m.update(1_200, on.copy(assistantBusy = true))
        m.update(2_000, on) // over: settling until 3,500
        assertEquals(WakeState.PAUSED, m.update(3_400, on))
        assertEquals(WakeState.COOLDOWN, m.update(3_500, on))
        assertFalse(m.shouldCapture)
        assertFalse(m.onDetection(4_000))
        assertEquals(WakeState.COOLDOWN, m.update(10_999, on))
        assertEquals(WakeState.LISTENING, m.update(11_000, on))
    }

    @Test
    fun aDetectionThatArrivesAfterTheMicrophoneWasGivenUpIsCountedAndDropped() {
        val m = machine()
        m.update(0, on)
        m.update(100, on.copy(inCall = true))
        assertFalse(m.onDetection(150))
        assertEquals(WakeCounters(detections = 0, falseStarts = 0, suppressed = 1), m.counters)
        assertEquals(WakeState.PAUSED, m.state)
    }

    @Test
    fun aStartWithNothingSaidIsAFalseStart() {
        val m = machine()
        m.update(0, on)
        m.onDetection(10)
        m.onWakeTurnEnded(driverSpoke = true)
        assertEquals(0, m.counters.falseStarts)
        m.onWakeTurnEnded(driverSpoke = false)
        assertEquals(WakeCounters(detections = 1, falseStarts = 1, suppressed = 0), m.counters)
        m.restore(WakeCounters(12, 3, 4))
        assertEquals(WakeCounters(12, 3, 4), m.counters)
        m.resetCounters()
        assertEquals(WakeCounters(), m.counters)
    }

    @Test
    fun aMicrophoneThatFailsIsLeftAloneLongerEachTime() {
        val m = machine()
        m.update(0, on)
        m.onCaptureProblem(1_000, PauseReason.MIC_ERROR)
        assertEquals(WakeState.PAUSED, m.update(1_001, on))
        assertEquals(PauseReason.MIC_ERROR, m.reason)
        assertEquals(WakeState.PAUSED, m.update(5_999, on))
        assertEquals(WakeState.LISTENING, m.update(6_000, on)) // 5 s
        m.onCaptureProblem(6_100, PauseReason.MIC_ERROR)
        assertEquals(WakeState.PAUSED, m.update(16_099, on))
        assertEquals(WakeState.LISTENING, m.update(16_100, on)) // 10 s
        m.onCaptureProblem(20_000, PauseReason.SILENCED)
        assertEquals(WakeState.PAUSED, m.update(39_999, on))
        assertEquals(PauseReason.SILENCED, m.reason)
        assertEquals(WakeState.LISTENING, m.update(40_000, on)) // 20 s
        // Never longer than a minute between tries.
        var now = 40_000L
        repeat(6) {
            m.onCaptureProblem(now, PauseReason.MIC_ERROR)
            assertEquals(WakeState.LISTENING, m.update(now + WakeWordMachine.PROBLEM_MAX_WAIT_MS, on))
            now += WakeWordMachine.PROBLEM_MAX_WAIT_MS
        }
        // Once it has worked for a while the next failure starts from the short wait again.
        m.onCaptureHealthy()
        m.onCaptureProblem(now, PauseReason.MIC_ERROR)
        assertEquals(WakeState.PAUSED, m.update(now + 4_999, on))
        assertEquals(WakeState.LISTENING, m.update(now + 5_000, on))
    }

    @Test
    fun aPhoneCallDuringAFailureWaitStillWaitsForTheCall() {
        val m = machine()
        m.update(0, on)
        m.onCaptureProblem(0, PauseReason.MIC_ERROR)
        m.update(1_000, on.copy(inCall = true))
        assertEquals(PauseReason.MIC_ERROR, m.reason)
        m.update(6_000, on.copy(inCall = true))
        assertEquals(PauseReason.PHONE_CALL, m.reason)
        assertEquals(WakeState.PAUSED, m.update(7_000, on))
        assertEquals(WakeState.LISTENING, m.update(7_000 + WakeWordMachine.settleMs(PauseReason.PHONE_CALL), on))
    }
}

class OtherRecorderTrackerTest {
    private val mic = 1 // MediaRecorder.AudioSource.MIC
    private val recognition = 6 // VOICE_RECOGNITION
    private val call = 7 // VOICE_COMMUNICATION

    @Test
    fun nobodyElseRecordingMeansNothingToYieldTo() {
        assertFalse(OtherRecorderTracker().mustYield(0, emptyList()))
    }

    @Test
    fun anAppThatOpensTheMicrophoneGetsItAtOnce() {
        val t = OtherRecorderTracker(toleranceMs = 60_000)
        assertFalse(t.mustYield(0, emptyList()))
        assertTrue(t.mustYield(1_000, listOf(RecorderSeen(41, mic))))
        assertTrue(t.mustYield(9_000, listOf(RecorderSeen(41, mic))))
        // It has closed: nothing to yield to (the settle time is the state machine's business).
        assertFalse(t.mustYield(9_300, emptyList()))
        // The car's own assistant opening a recogniser is the same case.
        assertTrue(t.mustYield(20_000, listOf(RecorderSeen(57, recognition))))
    }

    @Test
    fun aRecordingThatNeverEndsIsListenedBesideAfterAWhile() {
        val t = OtherRecorderTracker(toleranceMs = 60_000)
        val always = listOf(RecorderSeen(7, recognition))
        assertTrue(t.mustYield(0, always))
        assertTrue(t.mustYield(59_999, always))
        assertFalse(t.mustYield(60_000, always))
        assertFalse(t.mustYield(600_000, always))
        // A new one beside the tolerated one is yielded to like any other.
        assertTrue(t.mustYield(600_100, always + RecorderSeen(8, mic)))
        assertFalse(t.mustYield(601_000, always))
        // If the long one stops and starts again it is new again.
        assertFalse(t.mustYield(700_000, emptyList()))
        assertTrue(t.mustYield(700_100, always))
    }

    @Test
    fun aCallIsNeverListenedBesideHoweverLongItLasts() {
        val t = OtherRecorderTracker(toleranceMs = 60_000)
        val inCall = listOf(RecorderSeen(3, call))
        assertTrue(t.mustYield(0, inCall))
        assertTrue(t.mustYield(3_600_000, inCall))
        for (source in listOf(2, 3, 4, 7)) assertTrue(OtherRecorderTracker.isCallAudio(source))
        for (source in listOf(0, 1, 5, 6, 9)) assertFalse(OtherRecorderTracker.isCallAudio(source))
    }
}

class EnergyGateTest {
    private fun chunk(level: Int, n: Int = 1_600) = ShortArray(n) { if (it % 2 == 0) level.toShort() else (-level).toShort() }

    @Test
    fun rmsOfASquareWaveIsItsLevel() {
        assertEquals(500f, EnergyGate.rmsOf(chunk(500)), 0.01f)
        assertEquals(0f, EnergyGate.rmsOf(ShortArray(0)), 0f)
    }

    @Test
    fun aQuietCabinKeepsTheDetectorAtRest() {
        val gate = EnergyGate()
        var passed = 0
        repeat(300) { passed += gate.offer(chunk(40 + it % 5)).size }
        assertEquals(0, passed)
        assertFalse(gate.isOpen)
        assertEquals(300L, gate.seen)
        assertEquals(0L, gate.passed)
    }

    @Test
    fun aVoiceOpensItAndTheStartOfTheWordComesWithIt() {
        val gate = EnergyGate(prerollChunks = 5, hangoverChunks = 20)
        val quiet = List(30) { chunk(40) }
        quiet.forEach { assertTrue(gate.offer(it).isEmpty()) }
        val word = chunk(900)
        val out = gate.offer(word)
        assertTrue(gate.isOpen)
        // The five chunks from just before, oldest first, then the loud one itself.
        assertEquals(6, out.size)
        assertTrue(out.last() === word)
        assertTrue(out.take(5).zip(quiet.takeLast(5)).all { (a, b) -> a === b })
    }

    @Test
    fun itStaysOpenThroughTheSilenceAfterTheWordThenCloses() {
        val gate = EnergyGate(hangoverChunks = 20)
        repeat(30) { gate.offer(chunk(40)) }
        gate.offer(chunk(900))
        // Twenty quiet chunks (2 s) still reach the detector, the twenty-first does not.
        repeat(20) { assertEquals("quiet chunk $it after the word", 1, gate.offer(chunk(40)).size) }
        assertTrue(gate.offer(chunk(40)).isEmpty())
        assertFalse(gate.isOpen)
    }

    @Test
    fun nothingIsEverHandedOverTwice() {
        val gate = EnergyGate(prerollChunks = 5, hangoverChunks = 3)
        val seen = HashSet<Int>()
        var id = 0
        fun feed(level: Int) {
            val c = chunk(level)
            c[0] = (id++).toShort() // a mark to tell the chunks apart
            for (part in gate.offer(c)) assertTrue("chunk ${part[0]} handed over twice", seen.add(part[0].toInt()))
        }
        repeat(20) { feed(40) }
        // Open, close and reopen quickly, several times over.
        repeat(8) {
            feed(900)
            repeat(5) { feed(40) }
        }
        assertTrue(seen.isNotEmpty())
    }

    @Test
    fun steadyRoadNoiseIsFollowedButAVoiceOverItStillOpens() {
        val gate = EnergyGate()
        repeat(50) { gate.offer(chunk(40)) }
        // The car pulls away: the noise is ten times louder and stays. It opens at first, then the quiet is relearned.
        repeat(1_500) { gate.offer(chunk(400)) }
        assertFalse("steady noise must not keep the detector busy for good", gate.isOpen)
        assertTrue(gate.offer(chunk(450)).isEmpty())
        // A voice over the noise (twice as loud) opens it.
        assertTrue(gate.offer(chunk(900)).isNotEmpty())
        // And when the car stops the quiet is found again at once, so a soft word in the still cabin opens it.
        repeat(40) { gate.offer(chunk(40)) }
        assertFalse(gate.isOpen)
        assertTrue(gate.offer(chunk(120)).isNotEmpty())
    }

    @Test
    fun theHissOfASilentInputNeverOpensIt() {
        val gate = EnergyGate()
        repeat(50) { gate.offer(chunk(1)) }
        assertTrue(gate.offer(chunk(6)).isEmpty())
        assertFalse(gate.isOpen)
    }
}
