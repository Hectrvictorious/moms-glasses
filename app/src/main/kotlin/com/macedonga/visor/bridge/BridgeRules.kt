package com.macedonga.visor.bridge

/** What may cross the bridge, and when. Plain logic, so the tests can play it out. */
object BridgeRules {
    /** An ask older than this is not run: it was meant for a moment that has passed. */
    const val MAX_AGE_MS = 10 * 60_000L

    /** Clocks differ; an ask this far ahead of the phone's is still taken. */
    const val MAX_AHEAD_MS = 2 * 60_000L

    /**
     * A key or typing meant for her screen as it was this long ago could land on something else by now. A tap is also
     * checked against the picture it was made on ([ScreenVisit.stillShows]), which needs no clock.
     */
    const val MAX_HANDS_AGE_MS = 2 * 60_000L

    /** A Claude API key as the console hands it out, or null: one word, starting sk-ant-. */
    fun claudeKey(text: String?): String? =
        text?.trim()?.takeIf { it.startsWith("sk-ant-") && it.length in 40..400 && it.none(Char::isWhitespace) }

    enum class Verdict { RUN, STALE, AHEAD, SEEN, UNKNOWN }

    fun judge(ask: Ask, now: Long, seen: Set<String>): Verdict = when {
        ask.act !in Acts.ALL -> Verdict.UNKNOWN
        ask.id in seen -> Verdict.SEEN
        now - ask.t > MAX_AGE_MS -> Verdict.STALE
        ask.act in Acts.SCREEN_HANDS && now - ask.t > MAX_HANDS_AGE_MS -> Verdict.STALE
        ask.t - now > MAX_AHEAD_MS -> Verdict.AHEAD
        else -> Verdict.RUN
    }

    // The glasses' link, power and hearing help. Not the assistant, the phone, timers, captures or media: those can
    // say what she asked, who she called or what she saw.
    private val SHARED = listOf(
        "Keep it on:", "Hearing:", "Bridge:", "Link:", "Connect failed:", "Verdict:", "Reason:", "Warning:",
        "Glasses build:", "Hinge:", "Charging:", "Power:", "No glasses set up", "Device status arrived",
    )

    /** The event log's lines Josh may see. A line is "HH:mm:ss.SSS  text". */
    fun shared(lines: List<String>): List<String> = lines.filter { line ->
        val text = line.substringAfter("  ", line)
        SHARED.any { text.startsWith(it) }
    }

    /** [lines] in parts of at most [max] characters, each small enough for ntfy once sealed. */
    fun parts(lines: List<String>, max: Int = 2_400): List<List<String>> {
        val out = mutableListOf<List<String>>()
        var part = mutableListOf<String>()
        var size = 0
        for (raw in lines) {
            val line = raw.take(max)
            if (size + line.length + 4 > max && part.isNotEmpty()) {
                out += part
                part = mutableListOf()
                size = 0
            }
            part += line
            size += line.length + 4
        }
        if (part.isNotEmpty()) out += part
        return out
    }
}

/**
 * When a status goes to Josh: the first, then on a change that has held for [SETTLE_MS] and comes [GAP_MS] after the
 * last, a trouble note at once (one a minute at most), and every [HEARTBEAT_MS] regardless, so a quiet page still knows
 * the phone is there.
 * ntfy.sh takes 250 messages a day from one address for free; a normal day here is well under a hundred.
 */
class Reporter {
    private var sent: Report? = null
    private var sentAt = 0L
    private var changedAt = 0L

    fun due(now: Report, at: Long): Boolean {
        val last = sent ?: return true
        if (at - sentAt >= HEARTBEAT_MS) return true
        if (!differs(last, now)) {
            changedAt = 0
            return false
        }
        if (changedAt == 0L) changedAt = at
        if (now.keep in TROUBLE && now.keep != last.keep && at - sentAt >= TROUBLE_GAP_MS) return true
        return at - changedAt >= SETTLE_MS && at - sentAt >= GAP_MS
    }

    fun sent(report: Report, at: Long) {
        sent = report
        sentAt = at
        changedAt = 0
    }

    private fun differs(a: Report, b: Report) =
        a.link != b.link || a.bluetooth != b.bluetooth || a.worn != b.worn || a.focus != b.focus || a.keep != b.keep || a.boost != b.boost ||
            a.charging != b.charging || band(a.battery) != band(b.battery) || band(a.phone) != band(b.phone) ||
            a.install != b.install || a.calls != b.calls || a.sound != b.sound || a.callTroubleAt != b.callTroubleAt ||
            a.ai != b.ai || a.background != b.background || a.voice?.troubleAt != b.voice?.troubleAt || a.settings != b.settings ||
            a.needs != b.needs || a.wake != b.wake ||
            a.model != b.model || a.style != b.style || a.allAround != b.allAround

    private fun band(percent: Int?) = when {
        percent == null -> -1
        percent <= 10 -> 0
        percent <= 20 -> 1
        else -> 2
    }

    companion object {
        const val SETTLE_MS = 20_000L
        const val GAP_MS = 3 * 60_000L
        const val TROUBLE_GAP_MS = 60_000L
        const val HEARTBEAT_MS = 60 * 60_000L

        /** Status reports in a day, past which only trouble goes out, up to [DAILY_MAX]. Answers to Josh always go. */
        const val DAILY = 150
        const val DAILY_MAX = 200
        val TROUBLE = setOf("refused", "gave_up", "bouncing", "retrying")
    }
}
