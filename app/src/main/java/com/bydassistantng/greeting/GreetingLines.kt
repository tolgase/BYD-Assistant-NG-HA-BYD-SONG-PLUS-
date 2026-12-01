package com.bydassistantng.greeting

import kotlin.random.Random

/**
 * Song PLUS 1.7.9: the opening line of the greeting, chosen from what is known when the driver gets in — the part of the
 * day, the day of the week, whether this is the first start of the day or the car is coming back from a short or a long
 * stop, how long the last ride was — and one remark about a real reading of the car when a reading is worth one.
 *
 * Nothing here reads the car: the caller gives what it has, and a reading that is missing (null) simply leaves out the
 * lines that need it. No number is ever made up. Pure, unit-tested.
 */
object GreetingComposer {
    enum class DayPart { EARLY_MORNING, MORNING, NOON, AFTERNOON, EVENING, LATE_NIGHT }

    enum class StopKind {
        /** The first time the driver gets in today. */
        FIRST_OF_DAY,

        /** Back within [SHORT_STOP_MS] of the car last moving (fuel, a shop, a school gate). */
        SHORT_STOP,

        /** Back later the same day. */
        LONG_STOP,

        /** Nothing is remembered (a fresh install): greeted as for the part of the day. */
        UNKNOWN,
    }

    enum class RemarkKind { BATTERY_LOW, FUEL_LOW, HOT, COLD, BATTERY_FULL, NICE }

    /** Every reading is what the car reported, rounded, or null when it did not. */
    data class Context(
        val hour: Int,
        /** 1 = Monday … 7 = Sunday. */
        val dayOfWeek: Int,
        val stop: StopKind = StopKind.UNKNOWN,
        /** How long the car has stood, in minutes, when that is known. */
        val stoppedMinutes: Int? = null,
        /** How long the ride before the stop was, in minutes, when that is known. */
        val lastRideMinutes: Int? = null,
        val batteryPercent: Int? = null,
        val fuelRangeKm: Int? = null,
        val outsideCelsius: Int? = null,
    )

    data class Composed(
        val opener: SpokenLine,
        val remark: SpokenLine?,
        val remarkKind: RemarkKind?,
        val remarkValue: Int?,
        /** A short stop: the opener is the whole greeting. */
        val brief: Boolean,
    ) {
        val ids: List<String> get() = listOfNotNull(opener.id, remark?.id)
        fun openerText(language: LineLanguage): String = opener.text(language)
        fun remarkText(language: LineLanguage): String? = remark?.text(language, remarkValue)
    }

    const val SHORT_STOP_MS = 30 * 60_000L

    /** The day turns at four in the morning, not at midnight: a drive home at one is still "today". */
    const val DAY_STARTS_HOUR = 4

    /** A ride at least this long, ended not long ago, is worth a word when the driver comes back. */
    const val LONG_RIDE_MIN = 60
    const val LONG_RIDE_RECENT_MIN = 180

    const val BATTERY_FULL_PERCENT = 90
    const val BATTERY_LOW_PERCENT = GreetingPrompt.LOW_BATTERY_PERCENT
    const val FUEL_LOW_KM = GreetingPrompt.LOW_FUEL_KM
    const val HOT_OUTSIDE_C = 33
    const val COLD_OUTSIDE_C = 8
    val NICE_OUTSIDE_C = 18..26

    fun dayPart(hour: Int): DayPart = when (((hour % 24) + 24) % 24) {
        in 4..6 -> DayPart.EARLY_MORNING
        in 7..11 -> DayPart.MORNING
        in 12..13 -> DayPart.NOON
        in 14..17 -> DayPart.AFTERNOON
        in 18..21 -> DayPart.EVENING
        else -> DayPart.LATE_NIGHT
    }

    /** The number of the day [atMs] falls on, for a clock [zoneOffsetMs] ahead of UTC, with the day starting at four. */
    fun dayNumber(atMs: Long, zoneOffsetMs: Long): Long = Math.floorDiv(atMs + zoneOffsetMs - DAY_STARTS_HOUR * 3_600_000L, 86_400_000L)

    /**
     * What kind of stop the driver is coming back from. A clock that went backwards (a time sync on wake) makes the
     * remembered times worthless: they are then ignored rather than believed.
     */
    fun classifyStop(nowMs: Long, lastMovingAtMs: Long?, lastGreetingAtMs: Long?, zoneOffsetMs: Long): StopKind {
        val moving = lastMovingAtMs?.takeIf { it <= nowMs }
        val greeted = lastGreetingAtMs?.takeIf { it <= nowMs }
        if (moving != null && nowMs - moving < SHORT_STOP_MS) return StopKind.SHORT_STOP
        if (moving == null && greeted == null) return StopKind.UNKNOWN
        val today = dayNumber(nowMs, zoneOffsetMs)
        val seenToday = listOfNotNull(moving, greeted).any { dayNumber(it, zoneOffsetMs) == today }
        return if (seenToday) StopKind.LONG_STOP else StopKind.FIRST_OF_DAY
    }

    /** The remark the readings call for, most useful first; null when no reading is worth one (or none was given). */
    fun remarkFor(c: Context): Pair<RemarkKind, Int>? {
        val battery = c.batteryPercent?.takeIf { it in 0..100 }
        val fuel = c.fuelRangeKm?.takeIf { it >= 0 }
        val outside = c.outsideCelsius?.takeIf { it in -40..60 }
        return when {
            battery != null && battery <= BATTERY_LOW_PERCENT -> RemarkKind.BATTERY_LOW to battery
            fuel != null && fuel <= FUEL_LOW_KM -> RemarkKind.FUEL_LOW to fuel
            outside != null && outside >= HOT_OUTSIDE_C -> RemarkKind.HOT to outside
            outside != null && outside <= COLD_OUTSIDE_C -> RemarkKind.COLD to outside
            battery != null && battery >= BATTERY_FULL_PERCENT -> RemarkKind.BATTERY_FULL to battery
            outside != null && outside in NICE_OUTSIDE_C -> RemarkKind.NICE to outside
            else -> null
        }
    }

    /** Every opener that fits [c]. */
    fun candidates(c: Context): List<SpokenLine> {
        val part = dayPart(c.hour)
        val afterLongRide = c.lastRideMinutes != null && c.lastRideMinutes >= LONG_RIDE_MIN &&
            c.stoppedMinutes != null && c.stoppedMinutes in 0..LONG_RIDE_RECENT_MIN
        return when (c.stop) {
            StopKind.SHORT_STOP -> GreetingLines.SHORT_STOP + if (afterLongRide) GreetingLines.AFTER_LONG_RIDE else emptyList()
            StopKind.LONG_STOP -> GreetingLines.LONG_STOP + GreetingLines.forPart(part) + if (afterLongRide) GreetingLines.AFTER_LONG_RIDE else emptyList()
            StopKind.FIRST_OF_DAY, StopKind.UNKNOWN -> GreetingLines.forPart(part) + GreetingLines.forDay(c.dayOfWeek, part)
        }
    }

    /**
     * The opener, and the remark when [withRemark] and a reading calls for one. [recent] is the ids said lately, oldest
     * first: a line in it is not chosen while another fits.
     */
    fun compose(c: Context, recent: List<String>, random: Random = Random.Default, withRemark: Boolean = true): Composed {
        val brief = c.stop == StopKind.SHORT_STOP
        val opener = LinePicker.pick(candidates(c), recent, random) ?: GreetingLines.forPart(dayPart(c.hour)).first()
        val due = if (withRemark && !brief) remarkFor(c) else null
        val remark = due?.let { LinePicker.pick(GreetingLines.remarks(it.first), recent, random) }
        return Composed(opener, remark, due?.first.takeIf { remark != null }, due?.second.takeIf { remark != null }, brief)
    }
}

/** The lines themselves. Friendly, a little witty, never a lecture; written by hand in each language. */
object GreetingLines {
    private fun l(id: String, en: String, fr: String, ar: String, tn: String) = SpokenLine(id, en, fr, ar, tn)

    val EARLY_MORNING = listOf(
        l("early.1", "Up before the sun — the road is all ours.", "Debout avant le soleil — la route est à nous.", "قبل شروق الشمس، والطريق كلّه لنا.", "فقت قبل الشمس، الثنية الكل لينا."),
        l("early.2", "Good morning, early bird. Let's ease into the day.", "Bonjour, lève-tôt. On démarre la journée en douceur.", "صباح الخير أيها المبكّر، لنبدأ اليوم على مهل.", "صباح الخير يا بكّار، نبداو النهار بالشوية."),
        l("early.3", "Good morning. The world is still asleep; it's lovely and quiet out there.", "Bonjour. Tout le monde dort encore, c'est le grand calme dehors.", "صباح الخير. الدنيا ما زالت نائمة والهدوء يعمّ الطريق.", "صباح الخير. الدنيا مازالت راقدة والثنية رايضة."),
        l("early.4", "An early start — that's how good days begin.", "Départ matinal — c'est ainsi que commencent les bonnes journées.", "بداية مبكّرة، هكذا تبدأ الأيام الجميلة.", "خرجة بكري، هكّا يبداو النهارات الباهية."),
        l("early.5", "Good morning! I hope there was time for a coffee.", "Bonjour ! J'espère que vous avez eu le temps d'un café.", "صباح الخير! أرجو أنك وجدت وقتاً لفنجان قهوة.", "صباح الخير! إن شاء الله لحقت شربت قهوتك."),
        l("early.6", "Hello, early riser. Let's take it nice and easy.", "Bonjour, lève-tôt. On y va tout doucement.", "أهلاً بالمبكّر. لنمضِ بهدوء وراحة.", "أهلا يا اللي فايق بكري. نمشيو بالشوية وبالراحة."),
    )

    val MORNING = listOf(
        l("morning.1", "Good morning! Glad to see you.", "Bonjour ! Ça fait plaisir de vous retrouver.", "صباح الخير! سعيد برؤيتك.", "صباح الخير! فرحت كي شفتك."),
        l("morning.2", "Morning! Fresh day, fresh start — let's go.", "Bonjour ! Nouvelle journée, nouveau départ — on y va.", "صباح النور! يوم جديد وبداية جديدة، هيّا بنا.", "صباح النور! نهار جديد وبداية جديدة، هيا بينا."),
        l("morning.3", "Good morning. Everything's ready, and so am I — whenever you like.", "Bonjour. Tout est prêt, et moi aussi — quand vous voulez.", "صباح الخير. كل شيء جاهز وأنا كذلك، ننطلق متى شئت.", "صباح الخير. كل شي حاضر وأنا حاضر، وقت ما تحب نمشيو."),
        l("morning.4", "Good morning! Let's make today a good one.", "Bonjour ! Faisons de cette journée une belle journée.", "صباح الخير! لنجعل هذا اليوم يوماً جميلاً.", "صباح الخير! نعملوه نهار باهي اليوم."),
        l("morning.5", "Good morning! You look ready for the day.", "Bonjour ! Vous avez l'air prêt pour la journée.", "صباح الخير! تبدو مستعداً لهذا اليوم.", "صباح الخير! باين عليك حاضر للنهار."),
        l("morning.6", "Morning! Nice to start the day together.", "Bonjour ! C'est agréable de commencer la journée ensemble.", "صباح الخير! جميل أن نبدأ اليوم معاً.", "صباح الخير! باهي برشا كي نبداو النهار مع بعضنا."),
    )

    val NOON = listOf(
        l("noon.1", "Hello! Midday already — the day is flying.", "Bonjour ! Déjà midi — la journée file.", "مرحباً! انتصف النهار بسرعة.", "عسلامة! نص النهار وصل فيسع."),
        l("noon.2", "Good day! I hope lunch is somewhere in the plan.", "Bonjour ! J'espère que le déjeuner est au programme.", "نهارك سعيد! أرجو أن يكون الغداء ضمن الخطة.", "نهارك زين! نتمنى الفطور داخل في البرنامج."),
        l("noon.3", "Hello there. Half the day done — nicely done.", "Bonjour. La moitié de la journée est faite — bien joué.", "أهلاً. قطعنا نصف اليوم، أحسنت.", "أهلا. نص النهار تعدّى، يعطيك الصحة."),
        l("noon.4", "Hi! Good to be back on the road together.", "Bonjour ! Content de reprendre la route ensemble.", "أهلاً! جميل أن نعود إلى الطريق معاً.", "أهلا! باهي برشا كي نرجعو للثنية مع بعضنا."),
        l("noon.5", "Hello! Lovely to see you again.", "Bonjour ! Contente de vous revoir.", "أهلاً! سعيد برؤيتك مجدداً.", "أهلا! فرحت كي شفتك مرة أخرى."),
    )

    val AFTERNOON = listOf(
        l("afternoon.1", "Good afternoon! Ready when you are.", "Bon après-midi ! On part quand vous voulez.", "مساء الخير! جاهز متى شئت.", "عسلامة! حاضر وقت ما تحب."),
        l("afternoon.2", "Good afternoon. The day is on its home stretch.", "Bon après-midi. La journée entame sa dernière ligne droite.", "مساء الخير. اليوم يقترب من ختامه.", "عسلامة. النهار قريب يكمل، مازال شوية برك."),
        l("afternoon.3", "Hello again! A fine afternoon for a drive.", "Rebonjour ! Un bel après-midi pour rouler.", "أهلاً من جديد! عصرٌ جميل للقيادة.", "أهلا مرة أخرى! عشية باهية للسياقة."),
        l("afternoon.4", "Good afternoon! Let's keep the good mood rolling.", "Bon après-midi ! Gardons la bonne humeur en route.", "مساء الخير! لنُبقِ المزاج الجميل معنا في الطريق.", "عسلامة! نخليو الجو الباهي معانا في الثنية."),
        l("afternoon.5", "Hi there! I hope the day is going well.", "Coucou ! J'espère que la journée se passe bien.", "أهلاً! أتمنى أن يومك يمضي على خير.", "أهلا! إن شاء الله النهار ماشي معاك بالباهي."),
        l("afternoon.6", "Good afternoon! Nice to have you back.", "Bon après-midi ! Content de vous retrouver.", "مساء الخير! سعيد بعودتك.", "عسلامة! مرحبا بيك من جديد."),
    )

    val EVENING = listOf(
        l("evening.1", "Good evening! Let's take it easy on the way.", "Bonsoir ! On y va tranquillement.", "مساء الخير! لنمضِ على مهل.", "مسا الخير! نمشيو بالشوية."),
        l("evening.2", "Good evening. The hard part of the day is done — the rest is the nice part.", "Bonsoir. Le plus dur est fait — reste le meilleur.", "مساء الخير. انتهى تعب النهار وبقي أجمل ما فيه.", "مسا الخير. تعب النهار وفى، وبقى الباهي."),
        l("evening.3", "Evening! The lights are coming on — a good hour for a drive.", "Bonsoir ! Les lumières s'allument — une belle heure pour rouler.", "مساء النور! بدأت الأضواء تشتعل، وقت جميل للقيادة.", "مسا النور! الأضواء شعلت، وقت باهي للدورة."),
        l("evening.4", "Good evening! Glad you're here.", "Bonsoir ! Ça fait plaisir de vous retrouver.", "مساء الخير! سعيد بوجودك.", "مسا الخير! فرحان بيك."),
        l("evening.5", "Good evening! Time to unwind a little.", "Bonsoir ! L'heure de souffler un peu.", "مساء الخير! حان وقت الاسترخاء قليلاً.", "مسا الخير! وقت نرتاحو شوية."),
        l("evening.6", "Evening! I hope the day was kind to you.", "Bonsoir ! J'espère que la journée a été douce.", "مساء الخير! أتمنى أن يومك كان لطيفاً.", "مسا الخير! نتمنى نهارك كان باهي."),
    )

    val LATE_NIGHT = listOf(
        l("late.1", "Hello, night owl. The roads are quiet tonight.", "Bonsoir, oiseau de nuit. Les routes sont calmes ce soir.", "أهلاً بساهر الليل. الطرق هادئة الليلة.", "أهلا يا سهّار. الثنية رايضة الليلة."),
        l("late.2", "A late one tonight — I'll keep you company.", "Il se fait tard — je vous tiens compagnie.", "تأخّر الوقت الليلة، سأكون رفيق الطريق.", "الوقت تعدّى الليلة، أنا نونسك في الثنية."),
        l("late.3", "Good evening. The night is calm; let's keep it that way.", "Bonsoir. La nuit est calme, gardons-la ainsi.", "مساء الخير. الليل هادئ، فلنتركه هادئاً.", "مسا الخير. الليل رايض، نخليوه رايض."),
        l("late.4", "Still up, I see. Let's get there nice and gently.", "Encore debout, à ce que je vois. On arrive à bon port, tout en douceur.", "ما زال السهر مستمراً، لنصل بهدوء وسلام.", "مازلت فايق نشوف. نوصلو بالشوية وبالسلامة."),
        l("late.5", "Hello there. Nice and calm — just how I like it.", "Bonsoir. Tout est calme, comme j'aime.", "أهلاً. الهدوء يعمّ، وهكذا أحبّه.", "أهلا. الدنيا رايضة، هكّا نحبها."),
    )

    val MONDAY = listOf(
        l("monday.1", "Good morning! New week, clean slate.", "Bonjour ! Nouvelle semaine, page blanche.", "صباح الخير! أسبوع جديد وصفحة جديدة.", "صباح الخير! جمعة جديدة وصفحة جديدة."),
        l("monday.2", "Monday morning — let's start the week gently.", "Lundi matin — commençons la semaine en douceur.", "صباح الاثنين، لنبدأ الأسبوع على مهل.", "صباح الاثنين، نبداو الجمعة بالشوية."),
    )

    val FRIDAY = listOf(
        l("friday.1", "Friday at last — the weekend is waving at us.", "Enfin vendredi — le week-end nous fait signe.", "أخيراً الجمعة، وعطلة نهاية الأسبوع تلوّح لنا.", "أخيرا الجمعة، والويكاند يشيرلنا."),
    )

    val WEEKEND = listOf(
        l("weekend.1", "Happy weekend! No rush today.", "Bon week-end ! Aujourd'hui, rien ne presse.", "عطلة سعيدة! لا استعجال اليوم.", "ويكاند مبروك! اليوم ما فما حتى زربة."),
        l("weekend.2", "A weekend drive — the best kind.", "Une balade du week-end — la meilleure qui soit.", "مشوار نهاية الأسبوع، أجمل المشاوير.", "دورة الويكاند، أحلى دورة."),
    )

    val SHORT_STOP = listOf(
        l("short.1", "Back already — let's carry on.", "Déjà de retour — on continue.", "عودة سريعة، لنكمل الطريق.", "رجعت فيسع، نكملو الثنية."),
        l("short.2", "That was quick. Off we go again.", "C'était rapide. C'est reparti.", "كان ذلك سريعاً. لننطلق من جديد.", "فيسع فيسع. هيا نعاودو نمشيو."),
        l("short.3", "Welcome back. I kept your place.", "Bon retour. J'ai gardé la place.", "أهلاً بعودتك. حافظتُ لك على مكانك.", "مرحبا بيك مرة أخرى. خليتلك بلاصتك."),
        l("short.4", "And we're back on the road.", "Nous revoilà sur la route.", "ها قد عدنا إلى الطريق.", "هانا رجعنا للثنية."),
        l("short.5", "Short break, done. Let's roll.", "Petite pause terminée. En route.", "استراحة قصيرة وانتهت. هيّا بنا.", "راحة صغيرة وكملت. هيا بينا."),
    )

    val LONG_STOP = listOf(
        l("back.1", "Welcome back! I hope that went well.", "Bon retour ! J'espère que tout s'est bien passé.", "أهلاً بعودتك! أرجو أن كل شيء مرّ بخير.", "مرحبا بيك! نتمنى كل شي تعدّى بالباهي."),
        l("back.2", "There you are. Ready for the next stretch.", "Vous revoilà. Prêt pour la suite.", "ها قد عدت. جاهز للمرحلة التالية.", "هاك جيت. حاضرين للباقي."),
        l("back.3", "Welcome back. I've been waiting patiently.", "Bon retour. J'ai attendu bien sagement.", "أهلاً بعودتك. انتظرتك بكل صبر.", "مرحبا بيك. استنيتك بالصبر."),
        l("back.4", "Good to see you again. Let's get going.", "Content de vous revoir. On y va.", "سعيد برؤيتك مجدداً. هيّا ننطلق.", "فرحت كي شفتك مرة أخرى. هيا نمشيو."),
    )

    val AFTER_LONG_RIDE = listOf(
        l("longride.1", "Welcome back — that was a good long drive earlier. I hope you stretched your legs.", "Bon retour — c'était une belle longue route tout à l'heure. J'espère que vous avez pu vous dégourdir les jambes.", "أهلاً بعودتك، كانت رحلة طويلة قبل قليل. أرجو أنك أخذت قسطاً من الراحة.", "مرحبا بيك، الثنية كانت طويلة قبيلة. نتمنى ارتحت شوية."),
        l("longride.2", "After a drive like that, the break was well earned. Welcome back.", "Après une telle route, la pause était bien méritée. Bon retour.", "بعد رحلة كهذه، كانت الاستراحة مستحقّة. أهلاً بعودتك.", "بعد ثنية كيما هاذيكا، الراحة جات في بلاصتها. مرحبا بيك."),
    )

    private val REMARKS: Map<GreetingComposer.RemarkKind, List<SpokenLine>> = mapOf(
        GreetingComposer.RemarkKind.BATTERY_FULL to listOf(
            l("full.1", "The battery is at {n} percent — we could go a long way on that.", "La batterie est à {n} pour cent — de quoi aller loin.", "البطارية عند {n} بالمئة، تكفينا لمشوار طويل.", "البطارية {n} في المية، تهزنا بعيد."),
            l("full.2", "{n} percent in the battery — full of energy, both of us.", "{n} pour cent de batterie — en pleine forme, tous les deux.", "{n} بالمئة في البطارية، كلانا بكامل طاقته.", "{n} في المية في البطارية، الزوز متاعنا بالفورمة."),
        ),
        GreetingComposer.RemarkKind.BATTERY_LOW to listOf(
            l("lowbat.1", "The battery is down to {n} percent — worth a charge when you get the chance.", "La batterie est à {n} pour cent — une recharge serait la bienvenue dès que possible.", "البطارية نزلت إلى {n} بالمئة، يُستحسن شحنها عند أول فرصة.", "البطارية هبطت لـ{n} في المية، تستاهل شارج كي تلقى فرصة."),
            l("lowbat.2", "Only {n} percent of battery left — I'd welcome a plug soon.", "Plus que {n} pour cent de batterie — une prise me ferait du bien.", "بقي {n} بالمئة فقط في البطارية، سأرحّب بمقبس قريباً.", "ما بقى كان {n} في المية في البطارية، نحب بريز في أقرب وقت."),
        ),
        GreetingComposer.RemarkKind.FUEL_LOW to listOf(
            l("lowfuel.1", "About {n} km of fuel left — a fill-up soon would be wise.", "Il reste environ {n} km d'essence — un plein bientôt serait sage.", "بقي وقود لنحو {n} كيلومتر، من الحكمة التزوّد قريباً.", "بقى إيسانس متاع {n} كيلومتر تقريبا، خير نعبّيو قريب."),
            l("lowfuel.2", "The fuel is good for roughly {n} km — let's keep a station in mind.", "L'essence tient encore environ {n} km — gardons une station en tête.", "الوقود يكفي لنحو {n} كيلومتر، لنتذكّر المرور بمحطة.", "الإيسانس يكفي {n} كيلومتر تقريبا، نخليو الكيوسك في بالنا."),
        ),
        GreetingComposer.RemarkKind.HOT to listOf(
            l("hot.1", "{n} degrees outside — the air conditioning is today's hero.", "{n} degrés dehors — la clim est l'héroïne du jour.", "{n} درجة في الخارج، المكيّف بطل اليوم.", "{n} درجة البرّة، الكليماتيزور هو بطل النهار."),
            l("hot.2", "It's {n} degrees out there — good thing we travel with our own shade.", "Il fait {n} degrés dehors — heureusement, on voyage avec notre ombre.", "الحرارة {n} درجة في الخارج، من حسن الحظ أن ظلّنا يسافر معنا.", "السخانة {n} درجة البرّة، مليح اللي الظل متاعنا معانا."),
        ),
        GreetingComposer.RemarkKind.COLD to listOf(
            l("cold.1", "{n} degrees outside — it's cosier in here.", "{n} degrés dehors — on est mieux ici, au chaud.", "الحرارة في الخارج {n} فقط، والدفء هنا أجمل.", "الحرارة البرّة {n} برك، ولهنا أدفى."),
            l("cold.2", "Only {n} degrees out there — a good day to stay behind glass.", "Seulement {n} degrés dehors — un bon jour pour rester derrière la vitre.", "الحرارة في الخارج {n} فقط، يوم مناسب للبقاء خلف الزجاج.", "الحرارة البرّة {n} برك، نهار متاع قعدة ورا البلّار."),
        ),
        GreetingComposer.RemarkKind.NICE to listOf(
            l("nice.1", "{n} degrees outside — just about perfect.", "{n} degrés dehors — presque parfait.", "{n} درجة في الخارج، جوّ شبه مثالي.", "{n} درجة البرّة، الطقس يعمل الكيف."),
            l("nice.2", "A pleasant {n} degrees out — window weather.", "Un agréable {n} degrés dehors — un temps à rouler vitre ouverte.", "{n} درجة لطيفة في الخارج، جوّ يستحقّ فتح النافذة.", "{n} درجة باهية البرّة، طقس متاع شبّاك محلول."),
        ),
    )

    fun forPart(part: GreetingComposer.DayPart): List<SpokenLine> = when (part) {
        GreetingComposer.DayPart.EARLY_MORNING -> EARLY_MORNING
        GreetingComposer.DayPart.MORNING -> MORNING
        GreetingComposer.DayPart.NOON -> NOON
        GreetingComposer.DayPart.AFTERNOON -> AFTERNOON
        GreetingComposer.DayPart.EVENING -> EVENING
        GreetingComposer.DayPart.LATE_NIGHT -> LATE_NIGHT
    }

    /** The lines that belong to a day of the week (1 = Monday … 7 = Sunday) at this part of the day; often none. */
    fun forDay(dayOfWeek: Int, part: GreetingComposer.DayPart): List<SpokenLine> = when {
        dayOfWeek == 1 && part in setOf(GreetingComposer.DayPart.EARLY_MORNING, GreetingComposer.DayPart.MORNING) -> MONDAY
        dayOfWeek == 5 && part in setOf(GreetingComposer.DayPart.AFTERNOON, GreetingComposer.DayPart.EVENING) -> FRIDAY
        dayOfWeek in 6..7 && part in setOf(GreetingComposer.DayPart.MORNING, GreetingComposer.DayPart.NOON, GreetingComposer.DayPart.AFTERNOON) -> WEEKEND
        else -> emptyList()
    }

    fun remarks(kind: GreetingComposer.RemarkKind): List<SpokenLine> = REMARKS.getValue(kind)

    /** Every line, for the tests. */
    val ALL: List<SpokenLine> get() = EARLY_MORNING + MORNING + NOON + AFTERNOON + EVENING + LATE_NIGHT + MONDAY + FRIDAY + WEEKEND +
        SHORT_STOP + LONG_STOP + AFTER_LONG_RIDE + REMARKS.values.flatten()
}
