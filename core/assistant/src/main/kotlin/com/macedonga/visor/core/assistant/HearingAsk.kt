package com.macedonga.visor.core.assistant

/** What the wearer wants of their hearing help. */
enum class HearingAsk {
    /** As strong as the glasses go. */
    FULL, LOUDER, LITTLE_LOUDER, SOFTER, LITTLE_SOFTER,

    /** As low as it goes, still on. */
    LOWEST, ON, OFF,
}

/** Hearing help's sound after an ask, and what the glasses say about it. */
data class HearingChange(val style: FocusStyle, val volume: Int, val words: String)

// From softest to strongest. Boosted is stronger than Standard at any level.
private val STEPS = listOf(
    FocusStyle.STANDARD to -2, FocusStyle.STANDARD to -1, FocusStyle.STANDARD to 0, FocusStyle.STANDARD to 2,
    FocusStyle.BOOSTED to 0, FocusStyle.BOOSTED to Hearing.MAX_VOLUME,
)
private val PLAIN = FocusStyle.STANDARD to 0
private val ORDER = compareBy<Pair<FocusStyle, Int>>({ it.first.ordinal }, { it.second })

/** Meta's assistant may stop hearing help to listen: off this short a time, it is still what she hears. */
private const val JUST_OFF_MS = 60_000L

/**
 * Whether hearing help is what she hears as she speaks at [now]: running or paused, or off only since [offAt], which a
 * question itself can cause. Not when it was stopped on purpose ([stoppedAt]), or while it makes way for music.
 */
fun hearsHelp(run: HearingRun, cause: HearingCause, offAt: Long, stoppedAt: Long, now: Long): Boolean = when {
    cause == HearingCause.MUSIC || cause == HearingCause.STREAMING_AUDIO -> false
    run != HearingRun.OFF -> true
    else -> offAt > 0 && now - offAt < JUST_OFF_MS && now - stoppedAt >= JUST_OFF_MS
}

/** [ask] carried out on hearing help as it sounds now. It follows the face, so the words for the strongest say so. */
fun hearingChange(ask: HearingAsk, style: FocusStyle, volume: Int): HearingChange {
    val now = style to volume
    val up = STEPS.firstOrNull { ORDER.compare(it, now) > 0 }
    val down = STEPS.lastOrNull { ORDER.compare(it, now) < 0 }
    val top = STEPS.last()
    fun at(s: Pair<FocusStyle, Int>, words: String) = HearingChange(s.first, s.second, words)
    return when (ask) {
        HearingAsk.FULL -> at(top, if (up == null) "Hearing help is already all the way up. Face the person you want to hear." else FULL_WORDS)
        HearingAsk.LOUDER, HearingAsk.LITTLE_LOUDER -> {
            // From soft, louder is back to the middle first, so it never leaps from one end to the other.
            val next = if (up == null) null else if (ask == HearingAsk.LOUDER && ORDER.compare(now, PLAIN) >= 0) top else up
            when (next) {
                null -> at(now, "Hearing help is already all the way up. Face the person you want to hear.")
                top -> at(top, FULL_WORDS)
                else -> at(next, "Okay, I turned hearing help up.")
            }
        }
        HearingAsk.SOFTER, HearingAsk.LITTLE_SOFTER -> {
            val next = if (ask == HearingAsk.SOFTER && ORDER.compare(now, PLAIN) > 0) PLAIN else down
            if (next == null) at(now, "Hearing help is as low as it goes. To turn it off, say: stop hearing help.")
            else at(next, "Okay, I turned hearing help down. If it's still too loud, tell me again.")
        }
        HearingAsk.LOWEST -> at(STEPS.first(), "Hearing help is as low as it goes. To turn it off, say: stop hearing help.")
        HearingAsk.ON -> at(now, "Turning hearing help on.")
        HearingAsk.OFF -> at(now, "Okay, hearing help is off. It comes back the next time you put your glasses on.")
    }
}

/**
 * The everyday sound after a boost button took the sound from [live] to [to]. Turned down for this wearing, [live] isn't
 * the everyday one ([stored]): that then only ever goes up.
 */
fun keptAfterBoost(live: Pair<FocusStyle, Int>, stored: Pair<FocusStyle, Int>, to: Pair<FocusStyle, Int>): Pair<FocusStyle, Int> =
    if (live == stored || ORDER.compare(to, stored) > 0) to else stored

private const val FULL_WORDS = "Hearing help is all the way up. Face the person you want to hear."

/**
 * Hearing help asked for in plain English, read without the model: "it's too loud", "turn it down a little", "I can't
 * hear", "turn on superhearing", "stop hearing help". Only whole sentences; anything else is left to the model.
 */
object HearingAsks {

    /**
     * [said] as an ask, or null. "Turn it down" names nothing, so it counts only while hearing help is [running]: then it
     * is what she hears.
     */
    fun parse(said: String, wake: List<String> = emptyList(), running: Boolean = true): HearingAsk? =
        read(CallAsks.plainWords(said), running) ?: read(CallAsks.plainWords(said, wake), running)

    private fun read(said: String, running: Boolean): HearingAsk? {
        val s = said.replace(NOT_WORD, " ").trim().replace(LEAD, "").replace(TAIL, "").trim()
        if (s.isEmpty()) return null
        val little = BIT.containsMatchIn(s)
        return when {
            SUPER_ON.matches(s) || FULL.matches(s) || CANT_HEAR.matches(s) || (running && FULL_IT.matches(s)) -> HearingAsk.FULL
            LOWEST.matches(s) || (running && LOWEST_IT.matches(s)) -> HearingAsk.LOWEST
            SUPER_OFF.matches(s) || DOWN.matches(s) || (running && DOWN_IT.matches(s)) -> if (little) HearingAsk.LITTLE_SOFTER else HearingAsk.SOFTER
            UP.matches(s) || (running && UP_IT.matches(s)) -> if (little) HearingAsk.LITTLE_LOUDER else HearingAsk.LOUDER
            HELP_ON.matches(s) -> HearingAsk.ON
            HELP_OFF.matches(s) -> HearingAsk.OFF
            else -> null
        }
    }

    private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")
    private val LEAD = Regex("^(?:(?:hey|hi|hello|ok|okay|please|now|oh my|oh|my(?= (?:it|that|this|everything|they|too) )|no|ouch|sorry|just|i think|i m afraid|i feel like|i find) )+")
    private val TAIL = Regex("(?: (?:please|now|again|for me|thank you|thanks|today|in here|dear))+$")
    private val BIT = Regex("\\b(?:little|bit|tad|touch|notch|slightly|smidge|smidgen)\\b")

    private const val SOME = "(?: (?:just )?(?:(?:a |one )?(?:little bit|little|bit|tad|touch|notch|smidge|smidgen)(?: more)?|slightly|some|some more|more|way))?"

    // "Super hearing" as the phone may write it.
    private const val SUPER = "(?:the |my )?super ?(?:hearing|herring|hearings|hear)(?: mode)?"
    private const val HELP = "(?:the |my |this |these )?(?:hearing(?: help| boost| aids?)?|conversation focus|voice boost)"

    // What she may call it without naming it.
    private const val IT = "(?:it|this|that|them|these|things|everything|everybody|everyone|the volume|volume|the sound|the noise|" +
        "(?:my |the |these )?glasses)"
    private const val FULLY = "(?: (?:all the way|as (?:high|loud) as (?:it goes|it can go|possible)|to the max|to maximum|full))"
    private const val IS = "(?: ?(?:is|are|s|re|sounds?|seems?|feels?|has gotten|have gotten|got|gets))(?: (?:just|still|really|getting|gotten|always|all|kind of|sort of))*"
    private const val VERY = "(?: (?:a little|a little bit|a bit|much|way|far|just|slightly))*"
    private const val WANT = "(?:i d like|i would like|i want|i need|can i have|could i have|can you get|could you get)"
    private const val QUIET = "(?:quieter|softer|lower|less loud|not so loud)"
    private const val LOUD = "(?:louder|stronger|higher)"

    private fun down(x: String) = "turn(?: back)? down $x$SOME|turn $x$SOME(?: back)? down$SOME|lower $x$SOME|make $x$SOME $QUIET|bring $x down$SOME|" +
        "$x down$SOME|$x$IS$VERY (?:(?:too|so|very|awfully|terribly) (?:loud|strong|noisy)|(?:pretty |quite )?loud)|$WANT $x (?:turned )?(?:down|lower|quieter|softer)$SOME"

    private fun up(x: String) = "turn(?: back)? up $x$SOME|turn $x$SOME(?: back)? up$SOME|raise $x$SOME|make $x$SOME $LOUD|bring $x up$SOME|" +
        "$x up$SOME|$x$IS$VERY too (?:quiet|soft|low|faint)|$WANT $x (?:turned )?(?:up|higher|louder)$SOME"

    private val SUPER_ON = Regex("(?:(?:turn on|start|switch on|use|give me|i need) )?$SUPER(?: on)?|(?:turn|switch|put) $SUPER(?: back)? on|turn(?: up)? $SUPER$FULLY?(?: up)?")
    private val SUPER_OFF = Regex("(?:turn off|stop|switch off|end|turn down|no more) $SUPER|(?:turn|switch) $SUPER (?:off|down)|$SUPER off")
    private fun fully(x: String, way: String) = Regex("turn $way $x$FULLY|turn $x$FULLY $way|turn $x $way$FULLY")
    private val FULL = fully(HELP, "up")
    private val FULL_IT = fully(IT, "up")
    private val LOWEST = fully(HELP, "down")
    private val LOWEST_IT = fully(IT, "down")
    private val CANT_HEAR = Regex(
        "(?:i|i still|i really) (?:can t|cant|cannot|can hardly|can barely|couldn t|could hardly|can t seem to) hear" +
            "(?: (?:you|him|her|them|people|anyone|anybody|anything|a thing|a word|everyone|what (?:he|she|they)(?: is| are| s| re) saying))?(?: (?:very |so |too )?(?:well|good|clearly))?|" +
            "(?:i m |i am )?having (?:a hard time|trouble|a lot of trouble) hearing(?: (?:you|him|her|them|people|anyone|everyone))?",
    )
    private val DOWN = Regex(down(HELP))
    private val DOWN_IT = Regex("${down(IT)}|(?:a little |a bit |much |way |far |just )*too (?:loud|strong|noisy)|not so loud|(?:a little |a bit |much )*(?:quieter|softer)|$IT(?: ?(?:is|are|s|re))? (?:hurts?|hurting) my ears?")
    private val UP = Regex(up(HELP))
    private val UP_IT = Regex("${up(IT)}|(?:a little |a bit |much )*louder")
    private val HELP_ON = Regex(
        "(?:turn(?: back)? on|start|switch on) $HELP|(?:turn|switch|put) $HELP(?: back)? on|$HELP on|" +
            "$HELP (?:(?:is |s |are )(?:off|not on|not working)|isn t on|isn t working|aren t working|(?:has |have )?stopped(?: working)?|quit|went off)",
    )
    private val HELP_OFF = Regex("(?:turn off|stop|switch off|shut off|no more|end) $HELP|(?:turn|switch|shut) $HELP off|$HELP off")
}
