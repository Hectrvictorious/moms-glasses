package com.macedonga.visor.core.assistant

import java.text.Normalizer
import java.util.Locale

/** Who looks after Super Twila on her phone: the words for what she can't fix herself name him. */
const val HELPER = "Josh"

/** What the app is called, in words the wearer hears: [own] on the phone of the one who looks after it. */
fun appName(own: Boolean): String = if (own) "Josh's Glasses" else "Super Twila"

/** The app may not [what] until [switch] is on in Phone access, for the model: the wearer turns it on when [own], else [HELPER]. */
fun notAllowed(own: Boolean, what: String, switch: String): String = "${appName(own)} may not $what yet. " +
    if (own) "Tell the wearer to turn on $switch in Josh's Glasses, Settings > Phone access."
    else "Tell the wearer that $HELPER can turn on $switch in Super Twila's Settings > Phone access."

/**
 * A call the wearer asked for in so many words: [who] as they said it, or a number; the number's [kind] (mobile, home,
 * work) when they said one; on WhatsApp; back to whoever called last ([back]); or for help ([emergency]).
 */
data class CallAsk(
    val who: String,
    val kind: String = "",
    val whatsApp: Boolean = false,
    val back: Boolean = false,
    val emergency: Boolean = false,
)

/**
 * How a call asked for in so many words went. [name] is whom it is to, or the number; [choices] are the names or the
 * kinds of number to pick from; [onPhone]: the call sounds on the phone, as the glasses aren't connected for calls.
 */
data class Dialed(val outcome: Outcome, val name: String = "", val choices: List<String> = emptyList(), val onPhone: Boolean = false) {
    enum class Outcome {
        CALLING,
        /** An emergency number: Android lets only the phone's own dialer call it. */
        EMERGENCY,
        NOT_FOUND,
        /** Several contacts match: [choices] are their names. */
        SEVERAL_PEOPLE,
        /** The contact has several numbers and none is the main one: [choices] are their kinds, when they differ. */
        SEVERAL_NUMBERS,
        /** The contact has no number of the kind asked for: [choices] are the kinds it has. */
        NO_SUCH_NUMBER,
        /** Super Twila may not place calls. */
        NO_CALLS,
        /** Super Twila may not read the contacts. */
        NO_CONTACTS,
        /** Super Twila may not read the call history, which calling back needs. */
        NO_CALL_LOG,
        /** No one has called. */
        NO_CALLER,
        /** The last call came from a hidden number. */
        HIDDEN_CALLER,
        /** A call is already under way. */
        BUSY,
        FAILED,
    }

    /** Outcomes that end on "Which one?": the next words may be the answer. */
    val asks: Boolean get() = choices.isNotEmpty() && outcome in CHOOSING

    private companion object {
        val CHOOSING = setOf(Outcome.SEVERAL_PEOPLE, Outcome.SEVERAL_NUMBERS, Outcome.NO_SUCH_NUMBER)
    }
}

/**
 * What the glasses say about [dialed]: plain words, ending with what to say or do next when there is something. [own]: the
 * wearer looks after this phone themselves.
 */
fun callWords(dialed: Dialed, ask: CallAsk, own: Boolean = false): String {
    fun fix(switch: String) = if (own) "Turn on $switch in the app's settings, under Phone access." else "$HELPER can turn that on."
    val name = dialed.name.ifEmpty { ask.who }
    return when (dialed.outcome) {
        Dialed.Outcome.CALLING -> "Calling $name${if (ask.whatsApp) " on WhatsApp" else ""}." +
            if (dialed.onPhone) " Hold your phone to your ear, because your glasses aren't connected for calls." else ""
        Dialed.Outcome.EMERGENCY -> "I can't call $name from your glasses. Please dial $name on your phone."
        Dialed.Outcome.NOT_FOUND -> "I couldn't find $name in your contacts. Say the name the way it's saved in your phone."
        Dialed.Outcome.SEVERAL_PEOPLE -> "More than one contact matches $name: ${spokenList(dialed.choices)}. Which one?"
        Dialed.Outcome.SEVERAL_NUMBERS -> if (dialed.choices.isEmpty()) {
            "$name has more than one number, and none is set as the main one. ${if (own) "Set one in your contacts." else "$HELPER can set one for you."}"
        } else {
            "$name has ${kinds(dialed.choices)}. Which one?"
        }
        Dialed.Outcome.NO_SUCH_NUMBER -> "I don't see ${withArticle(ask.kind)} number for $name." +
            if (dialed.choices.isEmpty()) "" else " There's ${kinds(dialed.choices)}. Which one?"
        Dialed.Outcome.NO_CALLS -> "${appName(own)} isn't allowed to make calls yet. ${fix("Place and answer calls")}"
        Dialed.Outcome.NO_CONTACTS -> "${appName(own)} can't see your contacts yet. ${fix("Contacts")} Until then, say the phone number."
        Dialed.Outcome.NO_CALL_LOG -> "${appName(own)} can't see your recent calls yet. ${fix("Call history")}"
        Dialed.Outcome.NO_CALLER -> "I don't see a recent call to return."
        Dialed.Outcome.HIDDEN_CALLER -> "The last call came from a hidden number, so I can't call it back."
        Dialed.Outcome.BUSY -> "You're already on a call."
        Dialed.Outcome.FAILED -> "The call to $name didn't go through. Try again, or call from your phone."
    }
}

/** "Anna, Anna Rossi and 2 more", for the ear. */
private fun spokenList(names: List<String>): String {
    val shown = names.take(3)
    val more = names.size - shown.size
    return when {
        more > 0 -> shown.joinToString(", ") + ", and $more more"
        shown.size > 1 -> shown.dropLast(1).joinToString(", ") + " and " + shown.last()
        else -> shown.joinToString()
    }
}

/** "a mobile and a home number". */
private fun kinds(kinds: List<String>): String {
    val each = kinds.map(::withArticle)
    val list = if (each.size > 1) each.dropLast(1).joinToString(", ") + " and " + each.last() else each.joinToString()
    return "$list number"
}

/** "a home", "an office", "another". */
private fun withArticle(kind: String): String = when {
    kind.isEmpty() || kind == "other" -> "another"
    kind.first() in "aeiou" -> "an $kind"
    else -> "a $kind"
}

/**
 * Calls asked for in plain English, read without the model so they work with no AI set up: "call Josh", "phone my
 * sister at home", "give Anna a ring", "call him back", "call 911". Anything else is left to the model.
 */
object CallAsks {

    /**
     * [said] as a call, or null when it asks for something else. [wake]: the wearer's own wake phrases ("Super Twila"),
     * which can come first, as the phone hears the whole utterance.
     */
    fun parse(said: String, wake: List<String> = emptyList()): CallAsk? =
        read(plainWords(said)) ?: wake.takeIf { it.isNotEmpty() }?.let { read(plainWords(said, it)) }

    private fun read(s: String): CallAsk? {
        if (s.isEmpty()) return null
        EMERGENCY.matchEntire(s)?.takeIf { !NOT_EMERGENCY.containsMatchIn(s) }?.let { m ->
            val spoken = m.groupValues[1]
            return CallAsk(if (spoken.any(Char::isDigit) || spoken.startsWith("nine")) "911" else "", emergency = true)
        }
        if (BACK.any { it.matches(s) }) return CallAsk("", back = true)
        GIVE.matchEntire(s)?.let { return person(it.groupValues[1], false) }
        MAKE.matchEntire(s)?.let { return person(it.groupValues[2], it.groupValues[1].startsWith("whatsapp")) }
        TALK.matchEntire(s)?.let { return person(it.groupValues[1].ifEmpty { it.groupValues[2] }, false) }
        GET_ME.matchEntire(s)?.let { return person(it.groupValues[1], false) }
        VERB.matchEntire(s)?.let { return person(once(it.groupValues[1]), false) }
        MISHEARD_RING.matchEntire(s)?.let { return person(once(it.groupValues[1]), false) }
        return null
    }

    /** Whom to call when it was said twice, as one does when nothing seems to happen: "josh ring josh" is "josh". */
    private fun once(who: String): String = AGAIN.matchEntire(who)?.groupValues?.get(1) ?: who

    /**
     * [said] as the answer to the "Which one?" after [dialed]: one of its names or kinds, by name, kind or place in the
     * list ("the second one"). Null when it isn't one.
     */
    fun followUp(said: String, ask: CallAsk, dialed: Dialed, wake: List<String> = emptyList()): CallAsk? {
        if (!dialed.asks) return null
        return pick(plainWords(said), ask, dialed) ?: wake.takeIf { it.isNotEmpty() }?.let { pick(plainWords(said, it), ask, dialed) }
    }

    private fun pick(plain: String, ask: CallAsk, dialed: Dialed): CallAsk? {
        val s = plain.replace(LEAD_IN, "").trim()
        if (s.isEmpty()) return null
        val nth = ORDINAL.find(s)?.let { ORDINALS.getValue(it.groupValues[1]) }
            ?.let { if (it < 0) dialed.choices.lastIndex else it }?.let { dialed.choices.getOrNull(it) }
        return if (dialed.outcome == Dialed.Outcome.SEVERAL_PEOPLE) {
            val name = dialed.choices.firstOrNull { plain(it) == plain(s) }
                ?: dialed.choices.filter { " ${words(it)} ".contains(" ${words(s)} ") }.singleOrNull()
                ?: nth
                ?: return null
            ask.copy(who = name)
        } else {
            val kind = KIND_WORD.find(s)?.let { kindOf(it.groupValues[1]) }
                ?: dialed.choices.firstOrNull { " $s ".contains(" $it ") }
                ?: nth
                ?: return null
            ask.copy(who = dialed.name, kind = kind)
        }
    }

    /** "Never mind", "no", "cancel": the wearer gives up the call. */
    fun cancels(said: String, wake: List<String> = emptyList()): Boolean =
        CANCEL.matches(plainWords(said)) || (wake.isNotEmpty() && CANCEL.matches(plainWords(said, wake)))

    /**
     * [said], in plain words, without the wearer's own wake [phrases] at its start: "super twila call josh" and "hey
     * super twila call josh" are "call josh". The phone's recogniser writes a phrase its own way ("super twyla",
     * "supertwila", "super tequila"), may hear only its end ("twila call josh"), and she may say it twice.
     */
    fun withoutWake(said: String, phrases: List<String>): String {
        var left = said
        repeat(MAX_WAKES) {
            val next = phrases.firstNotNullOfOrNull { withoutPhrase(left, it) }
                ?: left.replaceFirst(GREETING, "").takeIf { it != left }
                    ?.let { bare -> phrases.firstNotNullOfOrNull { withoutPhrase(bare, it) } }
                ?: return left
            left = next
        }
        return left
    }

    /** [said] after [phrase], or null when it doesn't start with it or nothing follows. */
    private fun withoutPhrase(said: String, phrase: String): String? {
        val heard = said.split(' ')
        val spoken = phrase.trim().split(SPACES)
        // The whole phrase, else its last words alone, when the start was cut off.
        for (from in spoken.indices) {
            val target = letters(spoken.drop(from).joinToString(""))
            if (target.length < MIN_WAKE_LETTERS) continue
            val n = spoken.size - from
            val slack = if (from == 0) target.length * 3 / 10 else target.length / 4
            // As many words as it was written with, else heard as one word fewer or one more; something must be left.
            for (k in listOf(n, n - 1, n + 1).filter { it in 1 until heard.size }) {
                if (distance(letters(heard.take(k).joinToString("")), target) <= maxOf(1, slack)) return heard.drop(k).joinToString(" ")
            }
        }
        return null
    }

    /** [said] is one of the wearer's own wake [phrases] and nothing more, spelled near enough ("hey super twyla"). */
    fun isWake(said: String, phrases: List<String>): Boolean {
        val heard = letters(said)
        val bare = letters(plain(said).replaceFirst(GREETING, ""))
        return heard.isNotEmpty() && phrases.any { near(heard, letters(it)) || near(bare, letters(it)) }
    }

    private fun near(heard: String, phrase: String) =
        phrase.length >= MIN_WAKE_LETTERS && distance(heard, phrase) <= maxOf(1, phrase.length / 4)

    /** The number in [who], said as digits or as words ("five five five, one two three four"), else null. */
    private fun digits(who: String): String? {
        val out = StringBuilder()
        for (t in who.split(' ')) {
            val d = DIGIT_WORDS[t]
            when {
                d != null -> out.append(d)
                t.isNotEmpty() && t.all { it.isDigit() || it in "+-()." } -> out.append(t.filter { it.isDigit() || it == '+' })
                else -> return null
            }
        }
        return out.toString().takeIf { n -> n.count(Char::isDigit) >= 3 }
    }

    /** The person part of a call: a name, maybe a kind of number, maybe WhatsApp. Null when it isn't a person. */
    private fun person(said: String, whatsAppAsked: Boolean): CallAsk? {
        var who = said
        var whatsApp = whatsAppAsked
        WHATSAPP.find(who)?.let {
            whatsApp = true
            who = who.removeRange(it.range)
        }
        if (OTHER_APP.containsMatchIn(who)) return null
        who = trimEnd(trimEnd(who).removeSuffix(" back"))
        var kind = ""
        (KIND_AFTER.find(who) ?: KIND_PLAIN.find(who))?.let {
            kind = kindOf(it.groupValues[1])
            // "Josh's cell phone" is Josh's.
            who = who.removeRange(it.range).trim().removeSuffix("'s")
        }
        if (kind.isEmpty()) {
            POSSESSIVE.matchEntire(who)?.let {
                who = it.groupValues[1]
                kind = it.groupValues[2].ifEmpty { it.groupValues[3] }.let { k -> if (k.isEmpty()) "" else kindOf(k) }
            }
        }
        who = digits(who) ?: who.trim()
        // "Josh, I need you to come over" is too long for a name, but it starts with one.
        if (!fits(who)) who = nameOnly(who)?.takeIf(::fits) ?: return null
        return CallAsk(who, kind, whatsApp)
    }

    /** The name at the start of [who] when a sentence follows it: "josh i fell" is "josh". Null when none does. */
    fun nameOnly(who: String): String? {
        val words = who.split(' ')
        // "Uncle Will" is a name; "Josh will you come" goes on after it.
        val at = words.withIndex().firstOrNull { (i, w) ->
            i > 0 && (w in SENTENCE_START || (w == "will" && words.getOrNull(i + 1) == "you") || (w == "help" && words.getOrNull(i + 1) == "me"))
        }?.index ?: return null
        return words.take(at).joinToString(" ")
    }

    /** A name or a number, not "me", "it off" or a whole sentence. */
    private fun fits(who: String): Boolean {
        if (who.isEmpty() || who.length > MAX_CHARS || who in NOT_A_NAME) return false
        val words = who.split(' ')
        if (words.size > MAX_WORDS || words.first() in NOT_A_NAME_START) return false
        return BREAKS.none { " $who ".contains(it) }
    }

    /**
     * [said] means the wearer's phone is lost: "find my phone", "I seem to have lost my phone", "where did I put my
     * phone?". Not someone else's, its charger, or a phone lost another day.
     */
    fun lostPhone(said: String, wake: List<String> = emptyList()): Boolean =
        listOf(plainWords(said), plainWords(said, wake)).any { s ->
            LOST_PHONE.any { it.containsMatchIn(s) } && !NOT_LOST_NOW.containsMatchIn(s)
        }

    /** Lower case, the wake word ("Hey Meta", or one of [wake]), politeness and punctuation gone, one space between words. */
    internal fun plainWords(said: String, wake: List<String> = emptyList()): String {
        var s = Normalizer.normalize(said, Normalizer.Form.NFC).lowercase(Locale.ROOT)
            .replace('’', '\'').replace('‘', '\'')
            .replace(PUNCTUATION, " ").replace(DASH, " ").replace(SPACES, " ").trim()
            .replaceFirst(WAKE, "")
        if (wake.isNotEmpty()) s = withoutWake(s, wake)
        while (true) {
            val t = s.replaceFirst(POLITE, "")
            if (t == s) break
            s = t
        }
        return trimEnd(s)
    }

    /** Without "please", "for me", "right now" and the like at the end. */
    private fun trimEnd(said: String): String {
        var s = said.trim()
        while (true) {
            val t = s.replaceFirst(FILLER_END, "").trim()
            if (t == s) return s
            s = t
        }
    }

    private fun kindOf(word: String): String = when (word) {
        "mobile", "cell", "cellphone", "cell phone", "mobile phone" -> "mobile"
        "home", "house", "landline", "home phone", "house phone" -> "home"
        "work", "office", "work phone", "office phone" -> "work"
        else -> word
    }

    private fun plain(s: String) = Normalizer.normalize(s.trim(), Normalizer.Form.NFD).replace(MARKS, "").lowercase(Locale.ROOT)

    /** Letters and digits only, one space between words: "Josh (son)" is "josh son". */
    private fun words(s: String) = plain(s).replace(NOT_WORD, " ").trim()

    /** Letters and digits only, no spaces: "Super Twila" is "supertwila". */
    private fun letters(s: String) = plain(s).filter(Char::isLetterOrDigit)

    /** How many letters to add, drop or change to make [a] into [b]. */
    private fun distance(a: String, b: String): Int {
        var last = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val row = IntArray(b.length + 1).also { it[0] = i }
            for (j in 1..b.length) row[j] = minOf(last[j] + 1, row[j - 1] + 1, last[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            last = row
        }
        return last[b.length]
    }

    private const val MAX_CHARS = 60
    // As short as a wake phrase enrolled on the glasses may be.
    private const val MIN_WAKE_LETTERS = 4
    private const val MAX_WORDS = 6
    // How often a wake phrase may come before the words.
    private const val MAX_WAKES = 3
    private const val KINDS = "mobile phone|mobile|cell phone|cellphone|cell|home phone|house phone|home|house|landline|work phone|work|office phone|office"

    private val SPACES = Regex("\\s+")
    private val MARKS = Regex("\\p{M}+")
    private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")
    private val PUNCTUATION = Regex("[,;:!?\"“”«»()]|\\.(?=\\s|$)")
    // A dash between words, not one in a number or a name.
    private val DASH = Regex("[–—]|(?<=\\s)-+(?=\\s)")
    private val GREETING = Regex("^(?:hey|hay|hi|hello|ok|okay)[\\s,.!]+")
    private val WAKE = Regex("^(?:(?:hey|hi|ok|okay|ehi|ei) )?(?:meta|mata|metta|matta|meda) ")
    private val POLITE = Regex(
        "^(?:hey|hi|hello|please|can you|could you|would you|will you|can u|i want to|i wanna|i'd like to|i would like to|i need to|" +
            "i should|i better|i'd better|i had better|i ought to|i have to|i've got to|" +
            "i want you to|i'd like you to|go ahead and|let's|um|uh|so|and|now|ok|okay|well|oh|dear|maybe|can i|could i|may i|" +
            "i think|i think i'd like to|i'd love to|i was hoping to|i was hoping you could|i was wondering if you could|" +
            "i wonder if you could|i was wondering if i could|do you think you could|do you suppose you could|would you mind|" +
            "help(?: me)?|i fell(?: down)?|i've fallen(?: down)?|" +
            "be able to|are you able to|are you there|try to|try and) ",
    )
    private val FILLER_END = Regex(" (?:please|for me|now|right now|right away|again|quickly|real quick|on speaker|on speakerphone|on the speaker)$")
    private val VERB = Regex("^(?:(?:call|phone|ring|dial|telephone)(?: up)? )+(.+)$")

    // Only for those she means to talk to: "I need milk" is no call.
    private val GET_ME = Regex("^(?:get me|get|i need|i want|i'd like) (${HELPER.lowercase(Locale.ROOT)}|my (?:son|daughter|husband|wife|brother|sister))$")
    private val SENTENCE_START = setOf(
        "i", "i'm", "i've", "i'd", "i'll", "it's", "he", "he's", "she", "she's", "we", "we're", "would", "could", "can",
        "for", "please", "there's", "something", "something's", "because", "hurry", "quickly", "is", "are",
    )
    private val TALK = Regex(
        "^(?:(?:talk|speak) (?:to|with)|get (?:a )?hold of|put me through to|get me through to) (.+)$|^get (.+) on the (?:phone|line)$",
    )
    private const val PHONE = "(?:my|the|that) (?:darn |silly |cell |mobile )?(?:phone|cellphone|cell)"
    // What may follow "my phone" and still mean it is lost now.
    private const val LOST_END = "(?: (?:again|somewhere|anywhere|around here|in (?:the|this|my) house|at the moment|right now|" +
        "i can't find it|i don't know where it is|i've looked everywhere|(?:and )?(?:can|could|will|would) you (?:please )?" +
        "(?:help|help me|help me find it|help me look for it|find it|ring it|call it|make it ring)))*$"
    private val LOST_PHONE = listOf(
        Regex("^(?:find|locate|ring|call|look for|make|where's|where is) $PHONE(?: ring| at| gone| got to| be)?$LOST_END"),
        Regex("\\bwhere (?:did|have|could|would|can|might|has|on earth is|in the world is) (?:i (?:have )?(?:put|left|leave|set|lay|laid) )?$PHONE(?: down| be| gone| go| got to| gotten to| get to| have gone| wander off)?$LOST_END"),
        Regex("\\bwhat (?:did i do|have i done) with $PHONE$LOST_END"),
        Regex("\\bi (?:must have |think i )?(?:put|left|set|laid) $PHONE(?: down)? (?:somewhere|someplace)$LOST_END"),
        Regex("\\b(?:lost|misplaced|mislaid|lost track of|lose|can't (?:seem to )?find|cannot (?:seem to )?find|couldn't find|" +
            "can't locate|having trouble finding|trying to find|looking for|look for|find|seen|(?:know|remember|think) where) $PHONE(?: is| went| has gone)?$LOST_END"),
        Regex("\\bwhere (?:i (?:put|left|set|laid) )$PHONE(?: down)?$LOST_END"),
        Regex("\\b$PHONE(?:'s| is| has| seems to be| seems to have| must be| went| appears to be)(?: gone)? ?(?:lost|missing|gone|disappeared|vanished|misplaced)$LOST_END"),
    )
    private val NOT_LOST_NOW = Regex(
        "\\b(?:if i|if you|what happens|what should|what do i do|how (?:do|did|can|to|many|often)|yesterday|last (?:week|month|year|night)|" +
            "never|almost|nearly|don't want|didn't|haven't lost|not lost|used to|found|settings?|call my phone (?:company|carrier))\\b",
    )
    // "Ring" is easily heard as one of these. Only a short name after it, so "bring the car around" isn't a call.
    private val MISHEARD_RING = Regex("^(?:bring|wring|rings|ringing) (?!the |my phone|some )((?:my )?[\\p{L}'.]+(?: [\\p{L}'.]+)?)$")
    private val AGAIN = Regex("^(.+?)(?: (?:call|phone|ring|dial) \\1)+$")
    private val GIVE = Regex("^(?:give|gimme) (.+?) a (?:call|ring|buzz|phone call)$")
    private val MAKE = Regex("^(?:make|place|start) an? (whatsapp |phone |voice )?call (?:to|with) (.+)$")
    private val BACK = listOf(
        Regex("^(?:call|ring|phone) (?:(?:him|her|them|it|that number|that person|the last caller|the last number|whoever (?:just )?called(?: me)?) )?back$"),
        Regex("^(?:call|ring|phone) (?:back )?(?:the )?last (?:caller|number|person|call)$"),
        Regex("^(?:call|ring|phone) (?:back )?(?:whoever|the person who|the one who) (?:just )?called(?: me)?$"),
        Regex("^return (?:the|that|my|this|his|her|their) (?:last |missed )?(?:phone )?call$"),
    )
    // With whatever she says after it: "call an ambulance, I fell". Not the police station, nor her emergency contact.
    private val EMERGENCY = Regex(
        "^(?:(?:help(?: me)?|please|quick|quickly|i fell(?: down)?|i've fallen(?: down)?|i'm hurt) )*" +
            "(?:call|phone|ring|dial|send|get|i need|i want|we need)(?: me| us| for)? (?:an? |the )?(ambulance|police|cops|fire department|fire brigade|firemen|" +
            "fire service|paramedics|emergency services|emergency|emergency number|911|9-1-1|9 1 1|nine one one|nine eleven)" +
            "(?! (?:station|department|contacts?|room|number|vet|non|chief|officer|\\d)\\b)(?: .*)?$",
    )
    // "I need the police report", but not "I need the police, report a break-in".
    private val NOT_EMERGENCY = Regex(
        "^(?:get|i need|i want|we need)(?: me| us| for)? (?:an? |the )?(?:ambulance|police|fire department|fire service|emergency) " +
            "(?:reports?(?! an? )|records?|calendar|schedule|blotter|scanner|bill|fundraiser|supper|auction)\\b",
    )
    private val WHATSAPP = Regex(" (?:on|with|using|via|over|through|in) whatsapp$")
    private val OTHER_APP = Regex(
        " (?:on|with|using|via|over|through|in) (?:a )?(?:video(?: call)?|facetime|zoom|messenger|facebook|teams|skype|signal|" +
            "telegram|duo|google meet|meet|instagram)$",
    )
    private val KIND_AFTER = Regex(" (?:on|at) (?:(?:his|her|their|the|my|your) )?($KINDS)(?: (?:phone|number|line))?$")
    private val KIND_PLAIN = Regex("(?<=\\S) (mobile phone|mobile|cell phone|cellphone|cell|home phone|house phone|landline|work phone|office phone)(?: (?:number|line))?$")
    private val POSSESSIVE = Regex("^(.+?)'s (?:phone number|phone|number|($KINDS)(?: (?:phone|number|line))?|([a-z]+) number)$")
    private val KIND_WORD = Regex("\\b($KINDS)\\b")
    private val LEAD_IN = Regex("^(?:(?:no|yes|yeah|i mean|it's|its|it is|the|call|ring|phone|try|on|at) )+")
    private val ORDINAL = Regex("\\b(first|second|third|fourth|fifth|sixth|last|1st|2nd|3rd)\\b")
    private val ORDINALS = mapOf(
        "first" to 0, "1st" to 0, "second" to 1, "2nd" to 1, "third" to 2, "3rd" to 2, "fourth" to 3, "fifth" to 4,
        "sixth" to 5, "last" to -1,
    )
    private val CANCEL = Regex(
        "^(?:no|nope|never ?mind|cancel|cancel that|cancel it|stop|forget it|forget about it|none|neither|nobody|no one|" +
            "not now|no thanks|no thank you|don't call|do not call|don't call anyone)$",
    )
    private val DIGIT_WORDS = mapOf(
        "zero" to '0', "oh" to '0', "o" to '0', "one" to '1', "two" to '2', "three" to '3', "four" to '4', "five" to '5',
        "six" to '6', "seven" to '7', "eight" to '8', "nine" to '9',
    )
    private val NOT_A_NAME = setOf(
        "my phone", "my cell", "my cell phone", "my cellphone", "my mobile", "my mobile phone", "the phone", "phone", "my number",
    )
    private val NOT_A_NAME_START = setOf(
        "me", "myself", "it", "it's", "off", "out", "for", "him", "her", "them", "us", "someone", "somebody", "anyone",
        "anybody", "everyone", "everybody", "this", "that", "these", "those", "in", "on", "at", "to", "up", "down", "of",
        "about", "what", "when", "where", "how", "why", "who", "if", "whether", "and", "or", "attention", "a", "an", "back",
        "time", "dibs", "shotgun",
    )
    private val BREAKS = listOf(" and ", " to ", " tell ", " say ", " ask ", " about ", " that ", " if ", " when ", " because ", " so ", " then ")
}
