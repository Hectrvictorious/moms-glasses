package com.macedonga.visor.core.assistant

import java.text.Normalizer
import java.util.Locale

/** What the wearer wants of their hearing help, and what the glasses say once it is done. */
enum class HearingAsk(val words: String) {
    /** As strong as the glasses go. It still follows the face, so the words say so. */
    FULL("Hearing help is all the way up. Face the person you want to hear."),

    /** Softer, still on. */
    SOFTER("Okay, I turned hearing help down. It's still on."),
    ON("Turning hearing help on."),
    OFF("Okay, hearing help is off. It comes back the next time you put your glasses on."),
}

/**
 * Hearing help asked for in plain English, read without the model: "turn on superhearing", "turn my hearing all the way
 * up", "turn off superhearing", "stop hearing help". Only whole sentences that name it; anything else is left alone.
 */
object HearingAsks {

    fun parse(said: String, wake: List<String> = emptyList()): HearingAsk? {
        val s = plain(said)
        return read(s) ?: read(plain(CallAsks.withoutWake(s, wake)))
    }

    private fun read(said: String): HearingAsk? {
        val s = said.replace(LEAD, "").replace(TAIL, "").trim()
        return when {
            SUPER_ON.matches(s) || UP.matches(s) -> HearingAsk.FULL
            SUPER_OFF.matches(s) || DOWN.matches(s) -> HearingAsk.SOFTER
            HELP_ON.matches(s) -> HearingAsk.ON
            HELP_OFF.matches(s) -> HearingAsk.OFF
            else -> null
        }
    }

    private fun plain(said: String) = Normalizer.normalize(said, Normalizer.Form.NFC).lowercase(Locale.ROOT)
        .replace(NOT_WORD, " ").trim()

    private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")
    private val LEAD = Regex("^(?:(?:hey|hi|ok|okay|meta|please|now|can you|could you|would you|will you|i want you to|i want to|i d like to|i d like you to) )+")
    private val TAIL = Regex("(?: (?:please|now|again|for me|thank you|thanks))+$")

    // "Super hearing" as the phone may write it.
    private const val SUPER = "(?:the |my )?super ?(?:hearing|herring|hearings|hear)(?: mode)?"
    private const val HELP = "(?:the |my )?(?:hearing(?: help| boost)?|conversation focus|voice boost)"
    private const val FULLY = "(?: (?:all the way|as (?:high|loud) as (?:it goes|it can go|possible)|to the max|to maximum))?"

    private val SUPER_ON = Regex("(?:(?:turn on|start|switch on|use|give me|i need) )?$SUPER(?: on)?|(?:turn|switch|put) $SUPER on|turn(?: up)? $SUPER$FULLY(?: up)?")
    private val SUPER_OFF = Regex("(?:turn off|stop|switch off|end|turn down|no more) $SUPER|(?:turn|switch) $SUPER (?:off|down)|$SUPER off")
    private val UP = Regex("turn up $HELP$FULLY|turn $HELP$FULLY up$FULLY|make $HELP louder")
    private val DOWN = Regex("turn down $HELP|turn $HELP(?: back)? down|make $HELP (?:quieter|softer)")
    private val HELP_ON = Regex("(?:turn on|start|switch on) $HELP|(?:turn|switch) $HELP(?: back)? on")
    private val HELP_OFF = Regex("(?:turn off|stop|switch off) $HELP|(?:turn|switch) $HELP off")
}
