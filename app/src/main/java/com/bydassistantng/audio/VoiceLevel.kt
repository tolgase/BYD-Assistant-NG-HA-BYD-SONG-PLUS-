package com.bydassistantng.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Song PLUS edition 1.7.1: a tiny, process-wide bus carrying the current voice amplitude (0..1) so the Home
 * microphone orb can react to the real sound in the cabin instead of a canned animation.
 *
 * [input] is written from the mic capture loop while the user speaks ([LivePcmRecorder]); [output] from the
 * playback loop while the assistant speaks ([LivePcmPlayer]). Both are lossy on purpose: only the latest value
 * matters, nothing is buffered, and the UI smooths and decays them into a lively meter on its own. Nothing here
 * ever leaves the device.
 */
object VoiceLevel {
    private val _input = MutableStateFlow(0f)
    private val _output = MutableStateFlow(0f)

    /** The live mic amplitude, 0..1 (0 = room tone, 1 = loud speech). */
    val input: StateFlow<Float> = _input.asStateFlow()

    /** The live playback amplitude of the assistant's own voice, 0..1. */
    val output: StateFlow<Float> = _output.asStateFlow()

    fun pushInput(rms: Int) { _input.value = normalise(rms) }
    fun pushOutput(rms: Int) { _output.value = normalise(rms) }

    fun resetInput() { _input.value = 0f }
    fun resetOutput() { _output.value = 0f }

    // pcm16 RMS runs 0..32767; speech through the processed mic sits well above the floor. Map a sensible band
    // onto 0..1 so quiet room tone reads as ~0 and ordinary speech fills most of the orb.
    private fun normalise(rms: Int): Float = ((rms - FLOOR) / SPAN).coerceIn(0f, 1f)

    private const val FLOOR = 420f
    private const val SPAN = 6800f
}
