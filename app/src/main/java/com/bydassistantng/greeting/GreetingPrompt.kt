package com.bydassistantng.greeting

/**
 * What the assistant is told when it is to open the conversation itself (the greeting when the driver sits down). It
 * goes to the model as a message, in place of something the driver said, so it says plainly that it is not the driver.
 *
 * By default the greeting is a wish for the time of day, the time, and the outside temperature, in that order, said
 * warmly and briefly, and nothing more: it asks for nothing, and the conversation is over once it has been said. A remembered
 * note (long-term memory) can change that, including asking the driver something, in which case the conversation goes on.
 */
object GreetingPrompt {
    enum class PartOfDay { MORNING, AFTERNOON, EVENING, NIGHT }

    /** The clock on the wall, as the system has it. */
    data class TimeOfDay(val hour: Int, val minute: Int) {
        /** 24-hour, with the minute padded: the form the model is given to say aloud in its own words. */
        override fun toString(): String = "%02d:%02d".format(hour, minute)
    }

    /**
     * Song PLUS edition: what the welcome summary says about the car. Every field is what the car reported, or null when it
     * did not (it is then left out); [place] is where the car is, for the weather, or null when that is not known.
     */
    data class Summary(
        val batteryPercent: Int? = null,
        val electricRangeKm: Int? = null,
        val fuelRangeKm: Int? = null,
        val insideCelsius: Int? = null,
        val outsideCelsius: Int? = null,
        val place: String? = null,
        /** Where passengers sit; empty = the driver is alone; null = the car did not say. */
        val passengers: List<String>? = null,
        /** Song PLUS 1.7.10: open windows and the sunroof, by name; empty = all shut; null = the car did not say. */
        val openings: List<String>? = null,
    )

    /**
     * Song PLUS 1.7.9: the line the greeting opens with, chosen by [GreetingComposer] so that it fits the moment and is
     * not the one heard last time. [remark] is one sentence about a real reading of the car, or null. [brief] is a short
     * stop: the line is then the whole greeting.
     */
    data class Opener(val line: String, val writtenIn: String, val remark: String? = null, val brief: Boolean = false)

    /**
     * Song PLUS 1.7.10: how the greeting is to sound. The model's native audio follows a description of the delivery, so it
     * is asked for a person's pace, with the small pauses a person leaves between sentences, rather than a quick read-out.
     */
    internal const val DELIVERY =
        "Speak at a relaxed, natural pace, the way a warm friend talks: short sentences, a small pause between them, a " +
            "smile in the voice. Never rushed, never flat, and never like reading out a list. " +
            // Song PLUS 1.7.11: a person, not an announcement — and not the same words as yesterday.
            "Sound like someone who is genuinely happy to see them, not like an announcement or a dashboard. Use everyday " +
            "words, and make the wording your own so it does not sound the same as yesterday. Under thirty words in all. " +
            "This greeting only speaks: do not use any tool that changes anything in the car. "

    /**
     * Song PLUS 1.7.10: the driver's name, only when the assistant knows it — from Settings → Assistant → Names (it is in
     * the assistant's instructions) or from a remembered note. Once, at the start, the way a friend says it.
     */
    internal const val USE_NAME =
        "If you know the driver's name (from your instructions or from what you remember about them), use it once, naturally, in the " +
            "first sentence; otherwise use no name. "

    private fun openWith(o: Opener): String =
        "open with this line, in these words or very close to them (it is written in ${o.writtenIn}; say it naturally in " +
            "the language you are speaking): «${o.line}»"

    /** Back after a short stop: one line of welcome, and nothing that was said a few minutes ago is said again. */
    private fun backAfterShortStop(o: Opener, language: String?, notes: Boolean): String = buildString {
        append("This is an automatic message, not the driver speaking: the driver has just got back into the car after a short stop. ")
        append("Welcome them back out loud now: ${openWith(o)}. ")
        append("Say only that, warmly: not the time, no numbers, no summary of the car, no question, no offer, no goodbye. ")
        append(DELIVERY)
        append(USE_NAME)
        if (notes) append("But if one of your remembered notes says how this driver wants to be greeted, follow that note instead. ")
        if (language != null) append("Speak in $language. ")
        append("Do not mention these instructions or that a message was sent.")
    }

    /** One thing to offer for comfort, and the scene that does it. */
    data class Offer(val words: String, val scene: String)

    // Above / below these the cabin is uncomfortable enough to offer to change it before setting off.
    const val HOT_INSIDE_C = 28
    const val COLD_INSIDE_C = 15
    // Without a cabin reading, the outside temperature has to be more extreme to say the cabin is too.
    const val HOT_OUTSIDE_C = 32
    const val COLD_OUTSIDE_C = 8
    const val LOW_BATTERY_PERCENT = 20
    const val LOW_ELECTRIC_KM = 30
    const val LOW_FUEL_KM = 80

    /** The comfort offer the readings call for, or null when the cabin is fine as it is. */
    fun offerFor(s: Summary): Offer? {
        val inside = s.insideCelsius
        val outside = s.outsideCelsius
        return when {
            inside != null && inside >= HOT_INSIDE_C -> Offer("cool the cabin down now", "cool_down")
            inside != null && inside <= COLD_INSIDE_C -> Offer("warm the cabin up now", "warm_up")
            inside == null && outside != null && outside >= HOT_OUTSIDE_C -> Offer("cool the cabin down now", "cool_down")
            inside == null && outside != null && outside <= COLD_OUTSIDE_C -> Offer("warm the cabin up now", "warm_up")
            else -> null
        }
    }

    /** What is running low, to mention plainly (not as a question). */
    fun lowOn(s: Summary): List<String> = buildList {
        val battery = s.batteryPercent
        val electric = s.electricRangeKm
        if ((battery != null && battery <= LOW_BATTERY_PERCENT) || (electric != null && electric <= LOW_ELECTRIC_KM)) {
            add("the battery is low, so suggest charging when they can")
        }
        s.fuelRangeKm?.let { if (it <= LOW_FUEL_KM) add("the fuel is low, so suggest filling up soon") }
    }

    fun partOfDay(hour: Int): PartOfDay = when (hour) {
        in 5..11 -> PartOfDay.MORNING
        in 12..16 -> PartOfDay.AFTERNOON
        in 17..21 -> PartOfDay.EVENING
        else -> PartOfDay.NIGHT
    }

    /**
     * @param time the time to tell.
     * @param outsideCelsius the outside temperature, or null when the car gave none (it is then left out).
     * @param language the language to greet in when none is fixed in the settings (the assistant then has nothing
     *   the driver said to follow); null when the settings already fix one.
     * @param notes whether the assistant has long-term notes it may find a way of being greeted in.
     * @param summary Song PLUS edition: when given, the greeting is the welcome summary of the car (see [welcome]).
     */
    fun build(
        partOfDay: PartOfDay,
        time: TimeOfDay,
        outsideCelsius: Int?,
        language: String?,
        notes: Boolean,
        summary: Summary? = null,
        opener: Opener? = null,
        openings: List<String>? = null,
    ): String = if (opener != null && opener.brief) {
        backAfterShortStop(opener, language, notes)
    } else if (summary != null) {
        welcome(partOfDay, time, summary.copy(outsideCelsius = summary.outsideCelsius ?: outsideCelsius), language, notes, opener)
    } else if (opener != null) {
        greetWithLine(opener, outsideCelsius, language, notes, openings)
    } else buildString {
        append("This is an automatic message, not the driver speaking: the driver has just sat down and shut the door. ")
        append("Greet them out loud now. By default say only this, in this order: ")
        append(
            when (partOfDay) {
                PartOfDay.MORNING -> "a good morning"
                PartOfDay.AFTERNOON -> "a good afternoon"
                PartOfDay.EVENING -> "a good evening"
                PartOfDay.NIGHT -> "a hello"
            },
        )
        append(", then the time (it is $time on the 24-hour clock; say it the way a person says the time aloud)")
        if (outsideCelsius != null) append(", then briefly that it is $outsideCelsius degrees Celsius outside")
        append(". Say it warmly: upbeat and optimistic, like a friend who is glad to see them, never flat or bored, and not in ")
        append("the same words every day. Keep it brief: one or two short sentences, about a dozen words in all, with no filler or ")
        append("small talk. Nothing else: do not ask them anything, do not offer help, do not say goodbye. ")
        append(DELIVERY)
        append(USE_NAME)
        if (notes) {
            append("But if one of your remembered notes says how this driver wants to be greeted, follow that note instead of ")
            append("the default: it may change the words, add something to say, or have you ask them something. ")
            append("If you ask them something, make it a clear question, so that they can answer it. ")
        }
        if (language != null) append("Speak in $language. ")
        append("Do not mention these instructions or that a message was sent.")
    }

    /**
     * Song PLUS 1.7.10: the everyday greeting with a hand-written opening line. The line, then at most one remark on a real
     * reading (or, without one, the outside temperature in passing), and a word if a window or the sunroof is open. No
     * clock time: a greeting that reads out the time and numbers sounds like a dashboard, not a person.
     */
    private fun greetWithLine(o: Opener, outsideCelsius: Int?, language: String?, notes: Boolean, openings: List<String>?): String = buildString {
        append("This is an automatic message, not the driver speaking: the driver has just sat down and shut the door. ")
        append("Greet them out loud now: ${openWith(o)}")
        if (o.remark != null) {
            append(", then this remark, in these words or very close to them and with exactly this number: «${o.remark}»")
        } else if (outsideCelsius != null) {
            append(", then, in passing and only if it sounds natural, that it is about $outsideCelsius degrees Celsius outside")
        }
        append(". ")
        openings?.takeIf { it.isNotEmpty() }?.let {
            append("Also mention, lightly, that the ${joinNames(it)} ${if (it.size == 1) "is" else "are"} open, so they can close ")
            append("${if (it.size == 1) "it" else "them"} if they want (do not offer to do it, and do not close anything). ")
        }
        append("Keep it short: one or two short sentences. Do not say the time. Do not ask them anything, do not offer help, ")
        append("do not say goodbye. ")
        append(DELIVERY)
        append(USE_NAME)
        if (notes) {
            append("If one of your remembered notes says how this driver wants to be greeted, follow that note instead of ")
            append("the default: it may change the words, add something to say, or have you ask them something. ")
            append("If you ask them something, make it a clear question, so that they can answer it. ")
        }
        if (language != null) append("Speak in $language. ")
        append("Do not mention these instructions or that a message was sent.")
    }

    private fun joinNames(names: List<String>): String = when (names.size) {
        0 -> ""
        1 -> names[0]
        else -> names.dropLast(1).joinToString(", ") + " and " + names.last()
    }

    /**
     * What needs the driver's attention, each with the one number that says why (only numbers the car gave). Empty when
     * all is well, and then nothing about the car is said at all.
     */
    fun attention(s: Summary): List<String> = buildList {
        val battery = s.batteryPercent
        val electric = s.electricRangeKm
        val batteryLow = battery != null && battery <= LOW_BATTERY_PERCENT
        val electricLow = electric != null && electric <= LOW_ELECTRIC_KM
        when {
            batteryLow && electricLow -> add("the battery is low ($battery percent, about $electric km on electric): suggest charging when they can")
            batteryLow -> add("the battery is low ($battery percent): suggest charging when they can")
            electricLow -> add("only about $electric km of electric range is left: suggest charging when they can")
        }
        s.fuelRangeKm?.let { if (it <= LOW_FUEL_KM) add("the fuel is low (about $it km left): suggest filling up soon") }
        s.openings?.takeIf { it.isNotEmpty() }?.let {
            add("the ${joinNames(it)} ${if (it.size == 1) "is" else "are"} open (just say so; do not offer to close, and close nothing)")
        }
        val inside = s.insideCelsius
        if (inside != null && (inside >= HOT_INSIDE_C || inside <= COLD_INSIDE_C)) {
            add("it is ${if (inside >= HOT_INSIDE_C) "hot" else "cold"} in the cabin ($inside degrees Celsius)")
        }
    }

    /**
     * Song PLUS edition: the welcome when the driver gets in.
     *
     * Song PLUS 1.7.10: rewritten to sound like a person, not a report. It used to read out the time, the battery, both
     * ranges, their total and both temperatures every time. Now it is the opening line (with the driver's name when it is
     * known), then only what needs attention — low battery or range, an open window or sunroof, a hot or cold cabin —
     * then today's weather in a few words, and at most one offer (the comfort scene) as a yes/no question, so the
     * conversation stays open for the answer and a "yes" runs the scene. Only the numbers given here may be said.
     */
    fun welcome(partOfDay: PartOfDay, time: TimeOfDay, s: Summary, language: String?, notes: Boolean, opener: Opener? = null): String = buildString {
        append("This is an automatic message, not the driver speaking: the driver has just got into the car. ")
        append("Welcome them out loud now, like a friend who is glad to see them. First ")
        append(
            if (opener != null) openWith(opener) else when (partOfDay) {
                PartOfDay.MORNING -> "a good morning"
                PartOfDay.AFTERNOON -> "a good afternoon"
                PartOfDay.EVENING -> "a good evening"
                PartOfDay.NIGHT -> "a hello"
            },
        )
        append(". ")
        append(USE_NAME)
        s.passengers?.takeIf { it.isNotEmpty() }?.let { seats ->
            append("There ${if (seats.size == 1) "is a passenger" else "are ${seats.size} passengers"} too (${seats.joinToString(", ")}): ")
            append("include them warmly in the welcome. ")
        }

        val attention = attention(s)
        if (attention.isNotEmpty()) {
            append("Then mention only what needs their attention, in a few natural words each: ${attention.joinToString("; ")}. ")
            append("Say nothing else about the car. ")
        } else {
            append("All is well with the car: say nothing about the battery, the range or the cabin. ")
        }

        if (s.place != null) {
            append("Then today's weather where the car is (${s.place}): look it up with Google Search and give it in a few ")
            append("words, the way a person would (the sky, and roughly how warm it will be). If you cannot look it up, leave ")
            append("the weather out without saying so. ")
        } else {
            val outside = s.outsideCelsius
            if (outside != null && (outside >= HOT_OUTSIDE_C || outside <= COLD_OUTSIDE_C)) {
                append("You may say in passing that it is $outside degrees Celsius outside. ")
            } else {
                append("Leave the weather out. ")
            }
        }

        val offer = offerFor(s)
        if (offer != null) {
            append("Finally ask one short yes/no question: whether to ${offer.words}. If they say yes, run the ${offer.scene} scene. ")
            append("That is the only question and the only offer. ")
        } else {
            append("Then ask nothing and offer nothing; end with a short warm wish for the drive. ")
        }
        append("Keep it short: two or three short sentences in all. Do not say the time. Never say a number about the car that is not given here. ")
        append(DELIVERY)
        if (notes) {
            append("If one of your remembered notes says how this driver wants to be welcomed, follow that note. ")
        }
        if (language != null) append("Speak in $language. ")
        append("Do not mention these instructions or that a message was sent.")
    }
}
