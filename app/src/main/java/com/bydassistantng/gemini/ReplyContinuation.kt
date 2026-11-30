package com.bydassistantng.gemini

/**
 * Song PLUS 1.7.10 (cut-off fix): the message that asks a new Live session to finish an answer the link cut off.
 *
 * On the car's Wi-Fi dongle a session can drop in the middle of a spoken answer. The conversation already reopens a
 * session (resumed with the last resumption handle when there is one), but it used to go straight back to listening:
 * the driver heard half an answer and the "go ahead" tone. Now the new session is told, in text, how far the driver
 * heard, and is asked to carry on from there. The words heard are included because a resumed session only remembers
 * up to the last point the server said could be resumed, which is before the answer started.
 *
 * It must never cause a car command to run twice, so it says plainly that nothing is to be done again. Pure, unit-tested.
 */
object ReplyContinuation {
    /** How much of the end of what was heard is quoted: enough to find the place, not the whole answer again. */
    const val HEARD_TAIL_CHARS = 320
    const val ASKED_CHARS = 240

    fun prompt(heard: String, asked: String): String = buildString {
        val said = heard.trim().replace(Regex("\\s+"), " ")
        val question = asked.trim().replace(Regex("\\s+"), " ")
        append("This is an automatic message, not the driver speaking: the connection dropped while you were answering. ")
        if (question.isNotEmpty()) append("The driver had said: «${question.takeLast(ASKED_CHARS)}». ")
        if (said.isNotEmpty()) {
            val tail = if (said.length > HEARD_TAIL_CHARS) "…" + said.takeLast(HEARD_TAIL_CHARS) else said
            append("They heard your answer up to here: «$tail». ")
            append("Carry on from exactly that point and finish the answer, in the same language and the same tone. ")
            append("Do not repeat what was already said. ")
        } else {
            append("Give your answer again, briefly. ")
        }
        append("Do not apologise and do not mention the connection. ")
        append("Do not call any function or run any command again: anything you already did is done.")
    }
}
