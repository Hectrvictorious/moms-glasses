package com.macedonga.visor.core.assistant

/** What a turn's [TurnRecord.problem], as the diary keeps it, comes down to; null for a turn that lost nothing. */
fun voiceTrouble(problem: String): Trouble? {
    if (problem.isEmpty() || problem == ON_GLASSES || problem == Overtaken().message) return null
    if (problem == ANSWER_TOO_LATE || problem == "the glasses closed this question") return Trouble.SLOW
    if (problem == "no API key is set") return Trouble.NO_MODEL
    REFUSED.find(problem)?.let { m ->
        val code = m.groupValues[1].toInt()
        return when (refusalOf(code, m.groupValues[2])) {
            Refusal.KEY -> Trouble.KEY
            Refusal.CREDIT -> Trouble.CREDIT
            Refusal.LIMIT -> Trouble.BUSY
            else -> if (code >= 500) Trouble.BUSY else Trouble.OTHER
        }
    }
    return when {
        OFFLINE.containsMatchIn(problem) -> Trouble.OFFLINE
        SLOW.containsMatchIn(problem) -> Trouble.SLOW
        else -> Trouble.OTHER
    }
}

private val REFUSED = Regex("""^the model answered (\d{3}): (.*)""", RegexOption.DOT_MATCHES_ALL)
private val OFFLINE = Regex("unable to resolve host|failed to connect|unreachable|connection (?:refused|abort|reset)|connect timed out", RegexOption.IGNORE_CASE)
private val SLOW = Regex("timed out|^timeout$", RegexOption.IGNORE_CASE)
