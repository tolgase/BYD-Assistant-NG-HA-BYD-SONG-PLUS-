package com.bydassistantng.audio

/**
 * Song PLUS 1.7.11 (cut-off fix): whether a chunk of a reply starts a new reply on the car's voice channel.
 *
 * A reply is several seconds of audio streamed over the network. When the network stalls in the middle of one, the
 * speakers run dry for a moment. That gap used to be taken for the end of the reply: the voice track was let go, and when
 * the rest arrived a new track was opened, the volume set again and the music turned down again — and the car, switching
 * its amplifier back to the voice channel, swallowed the first words after the gap. While the conversation says a reply
 * is still coming (its turn is not complete), a gap is a gap, never an end. Pure.
 */
object ReplyGap {
    /** A sound starts a new reply: there is no track, or the last one ran out over [gapMs] ago and no turn is open. */
    fun startsNewReply(hasTrack: Boolean, msSinceLastSound: Long, turnOpen: Boolean, gapMs: Long): Boolean = when {
        !hasTrack -> true
        turnOpen -> false
        else -> msSinceLastSound > gapMs
    }

    /** The voice track may be let go (and the music given back) once it has played out, unless more of the reply is coming. */
    fun mayRetireTrack(remainingMs: Long, turnOpen: Boolean): Boolean = remainingMs <= 0L && !turnOpen
}
