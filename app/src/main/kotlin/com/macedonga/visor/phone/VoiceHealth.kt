package com.macedonga.visor.phone

import android.content.Context
import com.macedonga.visor.core.assistant.Diary
import com.macedonga.visor.core.assistant.ON_GLASSES
import com.macedonga.visor.core.assistant.Trouble
import com.macedonga.visor.core.assistant.TurnRecord
import com.macedonga.visor.core.assistant.TurnSource
import com.macedonga.visor.core.assistant.voiceTrouble
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable

/** Her voice questions over the last day, in numbers. Never what she asked or was told. */
@Serializable
data class VoiceDay(
    /** How often the glasses woke to the wake word. */
    val woke: Int = 0,
    /** Of those, how often no words followed. */
    val silent: Int = 0,
    val answered: Int = 0,
    val failed: Int = 0,
    /** The usual wait for the AI's answer, in seconds. */
    val seconds: Int? = null,
    /** Why the last failed one failed, a [com.macedonga.visor.core.assistant.Trouble] in lower case, and when; null once a later one worked. */
    val trouble: String? = null,
    val troubleAt: Long? = null,
)

/** Keeps when the glasses woke and the wake phrases they really listen for, and counts the diary's turns. */
@Singleton
class VoiceHealth @Inject constructor(@ApplicationContext context: Context, private val diary: Diary) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The glasses woke to a wake word; [phrases] are the ones they said they listen for. */
    @Synchronized
    fun woke(phrases: List<String>) {
        val now = System.currentTimeMillis()
        val edit = prefs.edit().putString(WAKES, (wakes(now) + now).takeLast(MAX_WAKES).joinToString(","))
        if (phrases.isNotEmpty()) edit.putString(PHRASES, ownPhrases(phrases).joinToString("\n"))
        edit.apply()
    }

    /** Claude took a new key: what failed for want of one is over. */
    fun keyTook() = prefs.edit().putLong(KEY_AT, System.currentTimeMillis()).apply()

    fun today(now: Long): VoiceDay = voiceDay(diary.turns.value, wakes(now), now, prefs.getLong(KEY_AT, 0))

    private fun wakes(now: Long) = prefs.getString(WAKES, "").orEmpty().split(',').mapNotNull { it.toLongOrNull() }.filter { now - it < DAY_MS }

    companion object {
        private const val PREFS = "voice_health"
        private const val WAKES = "wakes"
        private const val PHRASES = "phrases"
        private const val KEY_AT = "key_at"
        private const val MAX_WAKES = 200

        /** The wake phrases enrolled on the glasses, as they last gave them. */
        fun phrases(context: Context): List<String> =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(PHRASES, "").orEmpty().split('\n').filter { it.isNotBlank() }
    }
}

private const val DAY_MS = 24 * 60 * 60_000L

private val KEY_TROUBLE = setOf(Trouble.KEY, Trouble.CREDIT, Trouble.NO_MODEL)

// The microphone opens a moment after the wake word, and she may take her time.
private const val WORDS_WITHIN_MS = 60_000L

// Meta's own, which every pair answers to.
private val BUILT_IN = Regex("^(?:hey |ok |okay )?(?:meta|muse)$")

/** [phrases] without Meta's own. */
internal fun ownPhrases(phrases: List<String>): List<String> =
    phrases.map { it.trim() }.filter { it.isNotEmpty() && !BUILT_IN.matches(it.lowercase(Locale.ROOT)) }.distinct()

/**
 * Only a question the model answered ([TurnRecord.modelMs]) shows that it works: a call or hearing help needs none. A
 * failure for want of a good key is over once Claude took a new one, at [keyAt].
 */
internal fun voiceDay(turns: List<TurnRecord>, wakes: List<Long>, now: Long, keyAt: Long = 0): VoiceDay {
    val asked = turns.filter { it.source == TurnSource.GLASSES && now - it.at < DAY_MS }
    val failed = asked.filter { t -> voiceTrouble(t.problem).let { it != null && (t.at >= keyAt || it !in KEY_TROUBLE) } }
    // One still being answered has neither an answer nor a problem.
    val answered = asked.filter { it.problem.isEmpty() && it.modelMs > 0 && (it.answer.isNotEmpty() || it.actions.isNotEmpty()) }
    val last = failed.lastOrNull()?.takeIf { f -> answered.none { it.at > f.at } }
    return VoiceDay(
        woke = wakes.size,
        silent = wakes.count { w -> now - w > WORDS_WITHIN_MS && asked.none { it.at in w..w + WORDS_WITHIN_MS } },
        answered = answered.size + asked.count { it.problem == ON_GLASSES },
        failed = failed.size,
        seconds = answered.map { it.modelMs }.sorted().let { it.getOrNull(it.size / 2) }?.let { ((it + 500) / 1000).toInt() },
        trouble = last?.let { voiceTrouble(it.problem) }?.name?.lowercase(Locale.ROOT),
        troubleAt = last?.at,
    )
}
