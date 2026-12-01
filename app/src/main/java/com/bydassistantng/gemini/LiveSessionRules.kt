package com.bydassistantng.gemini

/**
 * Song PLUS 1.7.11 (cut-off review): the small decisions about a Live session that ends or has to be replaced, kept
 * apart from the conversation so they can be tested on their own. Pure.
 */
object LiveSessionRules {
    /**
     * Whether a session the server closed with [code] and [reason] is worth picking up on a new one.
     *
     * 1000 (a normal close: the session's time is up, after a "go away") and 1001 (going away), 1006 (the link dropped
     * without a close frame) and 1011 / 1013 / 1014 (the server's own trouble, try again) are accidents: the conversation
     * carries on. A refused key, an exhausted quota or a request the server calls invalid (1007 / 1008 / 1003) will fail
     * the same way on a new session, so the driver is told instead of hearing the connection go round in circles.
     */
    fun closeIsRecoverable(code: Int, reason: String): Boolean {
        val kind = ConnectionFailures.classifyClose(code, reason)
        return SessionRecovery.worthRetrying(kind)
    }

    /** What to tell the driver about a close that is not recovered. */
    fun closeKind(code: Int, reason: String): FailureKind = ConnectionFailures.classifyClose(code, reason)

    /**
     * Whether the next reconnect attempt should still carry the resumption handle. A handle the server turned down (it
     * expires after a while, and a refused one is refused every time) must not be tried again for the whole retry window:
     * that was nine seconds of silence and then "connection lost", although a fresh session would have opened at once.
     * The answer that was cut off is still finished on the fresh session, because the continuation quotes what was heard.
     *
     * [lastFailure] is why the previous attempt failed (null when it simply timed out with no answer).
     */
    fun resumeNextAttempt(resumeTried: Boolean, lastFailure: FailureKind?, timedOut: Boolean): Boolean {
        if (!resumeTried) return false
        // No network: the handle was never looked at, so it is kept for when the link is back.
        if (lastFailure == FailureKind.NO_NETWORK) return true
        // A timeout with no answer at all is the network too.
        if (lastFailure == null && timedOut) return true
        return false
    }

    /**
     * How long the server says it will keep a session that is going away ("10s", "1.5s", "250ms"), in milliseconds, or
     * null when it said nothing readable.
     */
    fun goAwayMs(timeLeft: String?): Long? {
        val t = timeLeft?.trim()?.lowercase() ?: return null
        return when {
            t.endsWith("ms") -> t.removeSuffix("ms").toDoubleOrNull()?.toLong()
            t.endsWith("s") -> t.removeSuffix("s").toDoubleOrNull()?.let { (it * 1000).toLong() }
            else -> t.toDoubleOrNull()?.let { (it * 1000).toLong() }
        }?.takeIf { it >= 0 }
    }

    /**
     * Whether a "go away" should move the conversation to a new session right now rather than at the next break: only
     * while the driver's turn is open and nothing has been said yet, so no words of theirs and none of the assistant's
     * are lost by moving. Otherwise the move waits for the end of the reply, and a session that closes before then is
     * picked up with the rest of the answer (see [ReplyContinuation]).
     */
    fun moveNowOnGoAway(listening: Boolean, speechHeard: Boolean, replyPlaying: Boolean): Boolean =
        listening && !speechHeard && !replyPlaying
}
