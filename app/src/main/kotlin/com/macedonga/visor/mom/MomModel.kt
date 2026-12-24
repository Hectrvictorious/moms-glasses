package com.macedonga.visor.mom

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.R
import com.macedonga.visor.bridge.Bridge
import com.macedonga.visor.bridge.GlassesNow
import com.macedonga.visor.connection.GlassesService
import com.macedonga.visor.connection.PhoneMessages
import com.macedonga.visor.core.assistant.Assistant
import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.assistant.Audience
import com.macedonga.visor.core.assistant.CallAsk
import com.macedonga.visor.core.assistant.CallAsks
import com.macedonga.visor.core.assistant.Dialed
import com.macedonga.visor.core.assistant.callWords
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.pairs.Pairs
import com.macedonga.visor.phone.PhoneLine
import com.macedonga.visor.settings.ownWakePhrases
import com.macedonga.visor.ui.allows
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch

/** What her home screen says about the glasses. */
data class HomeView(val news: News, val battery: Int?, val low: Boolean)

/** Her home screen and her people. The glasses are read and asked through the bridge's port, as Josh's buttons do. */
@HiltViewModel
class MomModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val bridge: Bridge,
    private val connection: GlassesConnection,
    private val pairs: Pairs,
    private val line: PhoneLine,
    private val people: MomPeople,
) : ViewModel() {
    private val _view = MutableStateFlow<HomeView?>(null)
    /** Null until the glasses have been looked at. */
    val view: StateFlow<HomeView?> = _view.asStateFlow()

    private val _family = MutableStateFlow<List<Person>?>(null)
    /** Null until the contacts have been read. */
    val family: StateFlow<List<Person>?> = _family.asStateFlow()

    private val _josh = MutableStateFlow<Person?>(null)
    val josh: StateFlow<Person?> = _josh.asStateFlow()

    private val _said = MutableStateFlow<String?>(null)
    /** How the last call went, in words. */
    val said: StateFlow<String?> = _said.asStateFlow()

    // Since when the glasses are being looked for; 0 while they are here.
    private var lookingSince = 0L
    private var focusAsked = 0L

    /** The pairs set up on this phone, read again: her screen in front may be the first thing to need them. */
    fun readPairs() = pairs.refresh()

    /** Looks at the glasses again, and starts reaching for them when nothing does yet, as the full home does. */
    fun look() {
        val stored = pairs.stored.value ?: return
        val allowed = context.allows(Manifest.permission.BLUETOOTH_CONNECT)
        if (allowed && stored.isNotEmpty() && !connection.running.value && !GlassesService.stoppedByUser) GlassesService.start(context)
        val now = System.currentTimeMillis()
        val g = bridge.glassesNow()
        if (g.linked) lookingSince = 0 else if (lookingSince == 0L) lookingSince = now
        val news = newsOf(
            g,
            setUp = stored.isNotEmpty() || bridge.pretending,
            allowed = allowed,
            bluetooth = context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true,
            patient = now - lookingSince < LOOKING_MS,
            asked = now - focusAsked < STARTING_MS,
        )
        _view.value = HomeView(news, g.battery.takeIf { g.linked }, g.linked && batteryLow(g))
    }

    /** The battery comes only when it moves, so the home in view asks for it now and then. */
    suspend fun refreshBattery() {
        if (bridge.glassesNow().link == GlassesNow.LINKED && !bridge.pretending) connection.refreshDeviceState()
    }

    fun tryAgain() {
        lookingSince = System.currentTimeMillis()
        bridge.reconnect()
        look()
    }

    /** Josh sees the glasses as they are now, for the call she is about to make. */
    fun tellJosh() = bridge.freshen()

    fun hearingOn() {
        focusAsked = System.currentTimeMillis()
        bridge.startFocus()
        look()
    }

    fun readPeople() {
        viewModelScope.launch {
            _josh.value = people.josh()
            _family.value = people.all()
        }
    }

    fun call(person: Person) {
        _said.value = null
        viewModelScope.launch {
            val ask = CallAsk(person.call)
            // The number is dialled; her words name the person.
            _said.value = callWords(line.dial(ask).copy(name = person.name), ask)
        }
    }

    fun forgetSaid() {
        _said.value = null
    }

    private companion object {
        const val LOOKING_MS = 20_000L
        const val STARTING_MS = 10_000L
    }
}

/** Where a question asked from the phone is. */
sealed interface Asked {
    data object Nothing : Asked
    data class Thinking(val question: String) : Asked
    data class Answered(val question: String, val answer: String) : Asked
    data class Failed(val question: String, @StringRes val why: Int) : Asked
}

/** Her questions from the phone: a call asked for in words is placed as from the glasses, the rest go to Claude. */
@HiltViewModel
class MomAskModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val assistant: Assistant,
    private val config: AssistantConfigStore,
    private val line: PhoneLine,
) : ViewModel() {
    private val _asked = MutableStateFlow<Asked>(Asked.Nothing)
    val asked: StateFlow<Asked> = _asked.asStateFlow()
    private var job: Job? = null

    // The call that ended on "Which one?", for her next words to answer.
    private var choosing: Pair<CallAsk, Dialed>? = null

    fun startOver() {
        job?.cancel()
        _asked.value = Asked.Nothing
    }

    /** As [startOver], and any "Which one?" is forgotten: she left the screen. */
    fun leave() {
        startOver()
        choosing = null
    }

    fun ask(words: String) {
        val question = words.trim().ifEmpty { return }
        job?.cancel()
        _asked.value = Asked.Thinking(question)
        job = viewModelScope.launch {
            _asked.value = try {
                answer(question)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Asked.Failed(question, R.string.mom_ask_failed)
            }
        }
    }

    private suspend fun answer(question: String): Asked {
        val wake = ownWakePhrases(context, null)
        val before = choosing
        choosing = null
        val call = before?.let { (ask, dialed) -> CallAsks.followUp(question, ask, dialed, wake) } ?: CallAsks.parse(question, wake)
        if (call != null) {
            val dialed = line.dial(call)
            if (dialed.asks) choosing = call to dialed
            return Asked.Answered(question, callWords(dialed, call))
        }
        if (!config.config.value.hasModel) return Asked.Failed(question, R.string.mom_ask_no_model)
        // As short and plain as the glasses say it.
        val id = assistant.askFromPhone(question, audience = Audience.GLASSES)
        val turn = assistant.turns.mapNotNull { turns -> turns.lastOrNull { it.interactionId == id && (it.answer.isNotEmpty() || it.problem.isNotEmpty()) } }.first()
        return when {
            turn.answer.isNotEmpty() -> Asked.Answered(question, turn.answer)
            !online() -> Asked.Failed(question, R.string.mom_ask_offline)
            else -> Asked.Failed(question, R.string.mom_ask_failed)
        }
    }

    private fun online(): Boolean {
        val net = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return net.getNetworkCapabilities(net.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }
}

/** Where a text she is writing is. */
sealed interface Texting {
    data object Choosing : Texting
    data class Ready(val words: String) : Texting
    data class Sending(val words: String) : Texting
    data class Sent(val words: String) : Texting
    data class Failed(val words: String) : Texting
}

/** One text: chosen or spoken, shown to her, and sent only on her tap. */
@HiltViewModel
class MomTextModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val messages: PhoneMessages,
) : ViewModel() {
    private val _texting = MutableStateFlow<Texting>(Texting.Choosing)
    val texting: StateFlow<Texting> = _texting.asStateFlow()

    /** Whether Super Twila may send it itself; if not, the phone's Messages app opens with it written. */
    val maySend: Boolean get() = context.allows(Manifest.permission.SEND_SMS)

    fun startOver() {
        _texting.value = Texting.Choosing
    }

    fun write(words: String) {
        words.trim().takeIf { it.isNotEmpty() }?.let { _texting.value = Texting.Ready(it) }
    }

    fun send(number: String) {
        val words = when (val t = _texting.value) {
            is Texting.Ready -> t.words
            is Texting.Failed -> t.words
            else -> return
        }
        _texting.value = Texting.Sending(words)
        viewModelScope.launch {
            val why = try {
                messages.text(number, words)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.toString()
            }
            // Left meanwhile, or already on another text: this one's end is not that one's.
            if (_texting.value == Texting.Sending(words)) _texting.value = if (why == null) Texting.Sent(words) else Texting.Failed(words)
        }
    }
}
