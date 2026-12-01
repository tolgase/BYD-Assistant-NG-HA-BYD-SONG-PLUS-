package com.bydassistantng.audio

import android.media.AudioManager
import android.telephony.TelephonyManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Song PLUS 1.7.11: the assistant never holds the microphone or the speaker during a phone call. */
class CallSignalsTest {
    private fun inCall(
        mode: Int? = AudioManager.MODE_NORMAL,
        telephony: Int? = null,
        telecom: Boolean? = null,
        hfpCall: Boolean = false,
        hfpAudio: Boolean = false,
    ) = CallSignals.inCall(mode, telephony, telecom, hfpCall, hfpAudio)

    @Test
    fun nothingGoingOnIsNoCall() {
        assertFalse(inCall())
        assertFalse(inCall(mode = null))
        assertFalse(inCall(telephony = TelephonyManager.CALL_STATE_IDLE, telecom = false))
    }

    @Test
    fun ringingOrInACallByTheAudioMode() {
        assertTrue(inCall(mode = AudioManager.MODE_RINGTONE))
        assertTrue(inCall(mode = AudioManager.MODE_IN_CALL))
        assertTrue(inCall(mode = AudioManager.MODE_IN_COMMUNICATION))
        assertTrue(inCall(mode = 4)) // call screening
    }

    @Test
    fun aBluetoothCallThatTheTelephonyStateDoesNotShowIsStillACall() {
        // The head unit has no SIM: a call on the paired phone shows only through the hands-free profile.
        assertTrue(inCall(telephony = TelephonyManager.CALL_STATE_IDLE, hfpCall = true))
        assertTrue(inCall(hfpAudio = true))
        assertTrue(CallSignals.hfpCallStateMeansCall(0)) // active
        assertTrue(CallSignals.hfpCallStateMeansCall(4)) // incoming
        assertFalse(CallSignals.hfpCallStateMeansCall(7)) // terminated
        assertFalse(CallSignals.hfpCallStateMeansCall(null))
    }

    @Test
    fun theTelephonyAndTelecomStatesCount() {
        assertTrue(inCall(telephony = TelephonyManager.CALL_STATE_RINGING))
        assertTrue(inCall(telephony = TelephonyManager.CALL_STATE_OFFHOOK))
        assertTrue(inCall(telecom = true))
    }

    @Test
    fun theAppsOwnCommunicationModeIsNotACall() {
        assertFalse(CallSignals.inCall(AudioManager.MODE_IN_COMMUNICATION, null, null, false, false, ownCommunicationMode = true))
        assertTrue(CallSignals.inCall(AudioManager.MODE_IN_CALL, null, null, false, false, ownCommunicationMode = true))
    }
}
