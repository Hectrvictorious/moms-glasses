package com.macedonga.visor.bridge

import android.bluetooth.BluetoothManager
import android.content.Context
import com.macedonga.visor.connection.GlassesService
import com.macedonga.visor.core.assistant.Hearing
import com.macedonga.visor.core.assistant.HearingRun
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.parseBuild
import com.macedonga.visor.core.connection.productId
import com.macedonga.visor.core.connection.productName
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.features.Features
import com.macedonga.visor.features.FocusKeeper
import com.macedonga.visor.outside.GlassesMotion
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

/** The glasses as the bridge sees them, in one value. */
data class GlassesNow(
    /** "connected", "connecting", "off" or "none" (no glasses set up). */
    val link: String,
    val worn: Boolean?,
    /** Conversation focus: "on", "paused", "off", or null before the glasses have said. */
    val focus: String?,
    /** What Keep it on is doing, a [com.macedonga.visor.features.KeepNote] in lower case. */
    val keep: String,
    /** How much louder the voice is, -2 to 2. */
    val boost: Int,
    val battery: Int?,
    val charging: Boolean?,
    /** The glasses' model as they name it: "Ray-Ban Meta (Gen 2)", else their own code name; null before they have said. */
    val model: String? = null,
    /** Conversation focus's style now, "standard" or "boosted". */
    val style: String? = null,
    /** Whether they could run Meta's all-around hearing, an [AllAround] in lower case. */
    val allAround: String? = null,
    /** The Keep it on switch, which [keep] can't tell while the glasses are away. */
    val keepOn: Boolean = true,
    /** Bluetooth is on in the phone. */
    val bluetooth: Boolean = true,
) {
    val linked: Boolean get() = link == LINKED
    val wearing: Boolean get() = linked && worn == true

    companion object {
        const val LINKED = "connected"
    }
}

/** What the bridge reads from the glasses and asks of them: hers in Super Twila, or pretend ones on a test phone. */
interface GlassesPort {
    fun now(): GlassesNow

    /** Conversation focus on now, in her chosen style. */
    fun startFocus()

    /** The voice boost, -2 to 2; glasses that are away take it when they connect. */
    fun setBoost(boost: Int)

    /** Hearing help comes on by itself from now on, as strong as the glasses go. */
    fun hearingReady()

    /** Try the glasses again now, starting the glasses service if it stopped. */
    fun reconnect()

    /** The glasses say [text] in their own voice. False when they couldn't: away, or not answering. */
    suspend fun say(text: String): Boolean
}

// How long words about what Josh does wait for an answer she is hearing.
private const val WAIT_MS = 8_000L

/** Her glasses, through Visor's connection and Super Twila's Keep it on. */
@Singleton
class RealGlasses @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connection: GlassesConnection,
    private val hearing: Hearing,
    private val features: Features,
    private val keeper: FocusKeeper,
    private val motion: GlassesMotion,
) : GlassesPort {

    override fun now(): GlassesNow {
        val s = connection.state.value
        val battery = s.device?.battery
        val linked = s.link == LinkState.READY
        // What the glasses say, since a swipe or a word to them changes it; away, what they get when next put on.
        val sound = hearing.state.value.takeIf { linked }
        return GlassesNow(
            link = when {
                s.noGlasses -> "none"
                linked -> GlassesNow.LINKED
                s.link == LinkState.DISCONNECTED || s.link == LinkState.LOST -> "off"
                else -> "connecting"
            },
            worn = s.device?.worn,
            focus = when (hearing.state.value.run) {
                HearingRun.ON -> "on"
                HearingRun.PAUSED, HearingRun.PAUSED_BY_USER -> "paused"
                HearingRun.OFF -> "off"
                HearingRun.UNKNOWN -> null
            },
            keep = keeper.note.value.name.lowercase(),
            boost = sound?.volume ?: features.focus.value.second,
            battery = battery?.percent?.toInt(),
            charging = battery?.charging,
            model = productName(productId(s.info?.build)) ?: s.info?.model?.ifEmpty { null } ?: parseBuild(s.info?.build)?.device,
            style = (sound?.style ?: features.focus.value.first).name.lowercase(),
            allAround = features.allAround(productId(s.info?.build)).name.lowercase(),
            keepOn = features.keepOn.value,
            bluetooth = context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled != false,
        )
    }

    override fun startFocus() = features.askFocus()

    override fun setBoost(boost: Int) = features.boostFocus(boost)

    override fun hearingReady() = features.hearingReady()

    override fun reconnect() = GlassesService.reconnect(context)

    override suspend fun say(text: String): Boolean = try {
        // Soon, even over an answer: she should know what Josh does as it happens.
        motion.say(text, WAIT_MS)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }
}
