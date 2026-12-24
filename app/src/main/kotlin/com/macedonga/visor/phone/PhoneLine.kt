package com.macedonga.visor.phone

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.os.Build
import android.provider.CalendarContract.Attendees
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import android.provider.CallLog
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import com.macedonga.visor.JOSH
import com.macedonga.visor.connection.PhoneCallControl
import com.macedonga.visor.connection.PhoneMessages
import com.macedonga.visor.connection.PhonePosition
import com.macedonga.visor.core.assistant.CallAsk
import com.macedonga.visor.core.assistant.CallAsks
import com.macedonga.visor.core.assistant.Dialed
import com.macedonga.visor.core.assistant.HELPER
import com.macedonga.visor.core.assistant.notAllowed
import com.macedonga.visor.core.assistant.Handset
import com.macedonga.visor.core.assistant.HandsetDone
import com.macedonga.visor.core.assistant.StoredText
import com.macedonga.visor.core.assistant.callWords
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.ui.allows
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The phone's own things for the model, in words it reads back to the wearer. */
@Singleton
class PhoneLine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val contacts: ContactFinder,
    private val calls: PhoneCallControl,
    private val messages: PhoneMessages,
    private val ringer: PhoneRinger,
    private val position: PhonePosition,
    private val log: EventLog,
    private val health: CallHealth,
    private val captureTexts: CaptureTexts,
) : Handset {

    override suspend fun call(who: String, kind: String, whatsApp: Boolean): HandsetDone = withContext(Dispatchers.IO) {
        val said = who.takeIf(::isPhoneNumber)?.filter { it.isDigit() || it == '+' }
        if (said != null && isEmergency(said)) return@withContext emergencyForModel(said)
        if (!whatsApp && !context.allows(Manifest.permission.CALL_PHONE)) {
            health.went(Dialed.Outcome.NO_CALLS)
            return@withContext HandsetDone(
                notAllowed("place calls", "Place and answer calls"),
                failed = true,
            )
        }
        if (inCall()) return@withContext HandsetDone("A call is already under way on the phone.", failed = true)
        val number = when (val pick = contacts.pick(who, kind)) {
            is Pick.Not -> {
                health.went(pick.outcome)
                return@withContext HandsetDone(pick.text, failed = !pick.ask, asked = pick.ask)
            }
            is Pick.One -> pick.number
        }
        if (isEmergency(number.number)) return@withContext emergencyForModel(number.number.filter { it.isDigit() })
        val why = if (whatsApp) calls.whatsAppCall(number.number) else calls.call(number.number)
        log.add("Phone: ${if (why == null) "calling" else "could not call"} ${number.label}${if (whatsApp) " on WhatsApp" else ""}${why?.let { ": $it" }.orEmpty()}")
        health.went(if (why == null) Dialed.Outcome.CALLING else Dialed.Outcome.FAILED)
        if (why != null) HandsetDone("The call to ${number.label} did not start: $why.", failed = true, subject = number.name)
        else HandsetDone(
            "Calling ${number.label}${if (whatsApp) " on WhatsApp" else ""}. Say only that, in a few words." +
                if (!whatsApp && health.sound() == CallSound.PHONE) " Add that the glasses aren't connected for calls, so the call is on the phone itself." else "",
            subject = number.name,
        )
    }

    override suspend fun dial(ask: CallAsk): Dialed = withContext(Dispatchers.IO) {
        placed(ask).also { health.went(it.outcome) }
    }

    private fun placed(ask: CallAsk): Dialed {
        // Android lets only the phone's own dialer call an emergency number, from any other app it calls no one.
        val said = ask.who.takeIf(::isPhoneNumber)?.filter { it.isDigit() || it == '+' }
        if (ask.emergency) return emergency(said ?: localEmergencyNumber())
        if (said != null && isEmergency(said)) return emergency(said)
        if (!ask.whatsApp && !context.allows(Manifest.permission.CALL_PHONE)) return Dialed(Dialed.Outcome.NO_CALLS)
        if (inCall()) return Dialed(Dialed.Outcome.BUSY)
        val target = if (ask.back) {
            if (!context.allows(Manifest.permission.READ_CALL_LOG)) return Dialed(Dialed.Outcome.NO_CALL_LOG)
            // "Who called?" and then "call them back" means the one just read out, not one who rang since or was answered.
            val last = told?.takeIf { System.currentTimeMillis() - it.at < TOLD_MS }?.caller ?: lastCaller()
                ?: return Dialed(Dialed.Outcome.NO_CALLER)
            if (last.number.isEmpty()) return Dialed(Dialed.Outcome.HIDDEN_CALLER)
            last
        } else {
            var pick = contacts.pick(ask.who, ask.kind, strict = true)
            // "Ring Josh, I fell": no one has that whole name, so the name it starts with.
            val short = CallAsks.nameOnly(ask.who)
            if (pick is Pick.Not && pick.why == Miss.NOT_FOUND && short != null) pick = contacts.pick(short, ask.kind, strict = true)
            when (pick) {
                is Pick.Not -> return Dialed(pick.outcome, pick.name.ifEmpty { short.orEmpty() }, pick.choices)
                is Pick.One -> pick.number
            }
        }
        if (isEmergency(target.number)) return emergency(target.number.filter { it.isDigit() })
        val why = if (ask.whatsApp) calls.whatsAppCall(target.number) else calls.call(target.number)
        log.add(
            "Phone: ${if (why == null) "calling" else "could not call"} ${target.label.ifEmpty { target.number }} by voice" +
                "${if (ask.whatsApp) " on WhatsApp" else ""}${why?.let { ": $it" }.orEmpty()}",
        )
        val name = spoken(target)
        return if (why != null) Dialed(Dialed.Outcome.FAILED, name)
        else Dialed(Dialed.Outcome.CALLING, name, onPhone = !ask.whatsApp && health.sound() == CallSound.PHONE)
    }

    /** An emergency number asked for: the phone's dialer opens with it, ready for her tap, as no app but the dialer may call it. */
    private fun emergency(number: String): Dialed {
        val opened = mayOpenApps(context) && runCatching {
            context.startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        log.add("Phone: $number asked for; only the phone's dialer may call it${if (opened) ", so it is open with the number" else ""}")
        return Dialed(Dialed.Outcome.EMERGENCY, number)
    }

    private fun emergencyForModel(number: String): HandsetDone {
        val dialed = emergency(number)
        return HandsetDone(
            "No call was made: Android lets only the phone's own dialer call $number. Tell the wearer exactly this: " +
                callWords(dialed, CallAsk(number)),
            failed = true,
        )
    }

    /** Android's own list where it has one, and the common ones where it doesn't. */
    private fun isEmergency(number: String): Boolean {
        if (number.filter { it.isDigit() } in EMERGENCY_NUMBERS) return true
        return runCatching { context.getSystemService(TelephonyManager::class.java)?.isEmergencyNumber(number) == true }.getOrDefault(false)
    }

    /** The emergency number where the phone is, by its network's country, else its SIM's or its language's. */
    private fun localEmergencyNumber(): String {
        val phone = context.getSystemService(TelephonyManager::class.java)
        val country = runCatching { phone?.networkCountryIso?.ifEmpty { phone.simCountryIso } }.getOrNull().orEmpty()
            .ifEmpty { Locale.getDefault().country }.lowercase(Locale.ROOT)
        return when (country) {
            "us", "ca", "mx", "pr", "gu", "vi", "as", "mp" -> "911"
            "gb" -> "999"
            "au" -> "000"
            "nz" -> "111"
            else -> "112"
        }
    }

    /** The newest incoming call in the call log, answered or not: its number is empty when it was hidden. Null when none. */
    private fun lastCaller(): ContactNumber? = runCatching {
        context.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER_PRESENTATION),
            "${CallLog.Calls.TYPE} IN (${INCOMING.joinToString()})",
            null, "${CallLog.Calls.DATE} DESC",
        )?.use { c ->
            if (!c.moveToFirst()) return@use null
            val number = c.getString(0).orEmpty()
            val shown = c.getInt(2) == CallLog.Calls.PRESENTATION_ALLOWED && isPhoneNumber(number)
            val name = c.getString(1)?.takeIf { it.isNotBlank() } ?: number.takeIf { shown }?.let(contacts::nameOf)
            ContactNumber(0, name.orEmpty(), if (shown) number else "", "", false)
        }
    }.getOrNull()

    /** A contact's name, or a number read digit by digit. */
    private fun spoken(n: ContactNumber): String =
        n.name.takeIf { it.isNotBlank() && !isPhoneNumber(it) } ?: n.number.filter { it.isDigit() }.toList().joinToString(" ")

    override suspend fun text(who: String, kind: String, message: String, photos: Int, videos: Int): HandsetDone = withContext(Dispatchers.IO) {
        if (!context.allows(Manifest.permission.SEND_SMS)) {
            return@withContext HandsetDone(
                notAllowed("send texts", "Text messages"), failed = true,
            )
        }
        val number = when (val pick = contacts.pick(who, kind)) {
            is Pick.Not -> return@withContext HandsetDone(pick.text, failed = !pick.ask, asked = pick.ask)
            is Pick.One -> pick.number
        }
        if (photos > 0 || videos > 0) return@withContext captureTexts.send(number, photos, videos, message)
        val why = messages.text(number.number, message)
        log.add("Phone: ${if (why == null) "texted" else "could not text"} ${number.label}${why?.let { ": $it" }.orEmpty()}")
        if (why != null) HandsetDone("The text to ${number.label} did not go: $why.", failed = true, subject = number.name)
        else HandsetDone("Sent to ${number.label}: \"$message\".", subject = number.name)
    }

    override suspend fun texts(from: String): List<StoredText>? = withContext(Dispatchers.IO) {
        if (!context.allows(Manifest.permission.READ_SMS)) return@withContext null
        // "My son" is a contact by nickname: his numbers find his texts too.
        val numbers = if (from.isEmpty()) emptyList() else when (val pick = contacts.pick(from, "")) {
            is Pick.One -> contacts.numbersOf(pick.number)
            is Pick.Not -> emptyList()
        }
        runCatching { messages.latest(from, numbers, MAX_TEXTS) }.getOrElse {
            log.add("Phone: the texts could not be read: ${it.message}")
            null
        }
    }

    // Who the last call read out as coming in was from, for "call them back" said right after.
    private class Told(val caller: ContactNumber, val at: Long)

    @Volatile
    private var told: Told? = null

    override suspend fun recentCalls(count: Int, missed: Boolean): HandsetDone = withContext(Dispatchers.IO) {
        if (!context.allows(Manifest.permission.READ_CALL_LOG)) {
            return@withContext HandsetDone(
                notAllowed("see the call history", "Call history"), failed = true,
            )
        }
        var incoming: ContactNumber? = null
        val lines = runCatching {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION,
                    CallLog.Calls.NUMBER_PRESENTATION),
                if (missed) "${CallLog.Calls.TYPE} = ${CallLog.Calls.MISSED_TYPE}" else null, null, "${CallLog.Calls.DATE} DESC",
            )?.use { c ->
                buildList {
                    while (size < count && c.moveToNext()) {
                        val dialable = c.getString(1)?.takeIf { it.isNotBlank() }
                        val name = c.getString(0)?.takeIf { it.isNotBlank() } ?: dialable?.let(contacts::nameOf)
                        val number = dialable ?: "a hidden number"
                        if (incoming == null && c.getInt(2) in INCOMING) {
                            val shown = c.getInt(5) == CallLog.Calls.PRESENTATION_ALLOWED && isPhoneNumber(number)
                            incoming = ContactNumber(0, name.orEmpty(), if (shown) number else "", "", false)
                        }
                        val who = if (name != null) "$name ($number)" else number
                        val what = when (c.getInt(2)) {
                            CallLog.Calls.MISSED_TYPE -> "missed call from $who"
                            CallLog.Calls.OUTGOING_TYPE -> "call to $who"
                            CallLog.Calls.REJECTED_TYPE -> "declined call from $who"
                            CallLog.Calls.BLOCKED_TYPE -> "blocked call from $who"
                            CallLog.Calls.VOICEMAIL_TYPE -> "voicemail from $who"
                            else -> "call from $who"
                        }
                        val minutes = c.getLong(4) / 60
                        add("$what, ${clock(c.getLong(3))}${if (minutes > 0) ", $minutes min" else ""}")
                    }
                }
            }.orEmpty()
        }.getOrElse { return@withContext HandsetDone("The call history could not be read: ${it.message}.", failed = true) }
        told = incoming?.let { Told(it, System.currentTimeMillis()) }
        HandsetDone(lines.joinToString("\n").ifEmpty { if (missed) "No missed calls." else "The call history is empty." })
    }

    override suspend fun findPhone(stop: Boolean): HandsetDone {
        if (stop) return HandsetDone(if (ringer.stop()) "The phone stopped ringing." else "The phone was not ringing.")
        val (started, why) = ringer.ring()
        if (!started) return HandsetDone("The phone is ringing already.")
        log.add("Phone: ringing so the wearer can find it")
        val seconds = PhoneRinger.RING_MS / 1000
        return HandsetDone("The phone rings for $seconds seconds, or until its screen turns on${why?.let { "; $it" }.orEmpty()}.")
    }

    override suspend fun location(): HandsetDone {
        val (fix, why) = whereNow()
        if (fix == null) return HandsetDone(why, failed = true)
        val place = address(fix)
        val minutes = (System.currentTimeMillis() - fix.time) / 60_000
        val where = "%.5f, %.5f, within %d m".format(Locale.ROOT, fix.latitude, fix.longitude, fix.accuracy.toInt()) +
            if (minutes > 0) ", $minutes min ago" else ""
        return HandsetDone(if (place != null) "$place ($where)." else "No address is known for it ($where).")
    }

    /** The phone's place, at most [staleMs] old, or null and why not, in words for the model. */
    private suspend fun whereNow(staleMs: Long = STALE_MS): Pair<Location?, String> {
        if (!context.allows(Manifest.permission.ACCESS_FINE_LOCATION) && !context.allows(Manifest.permission.ACCESS_COARSE_LOCATION)) {
            return null to notAllowed("use the phone's location", "Location")
        }
        if (!position.enabled()) return null to "Location is off on the phone; the wearer turns it on in the phone's quick settings."
        val fix = position.freshFix(FIX_MS) ?: position.fix()?.takeIf { System.currentTimeMillis() - it.time < staleMs }
            ?: return null to "The phone could not tell where it is just now." +
                if (!context.allows(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) {
                    if (JOSH) " Tell the wearer to set Location to Allow all the time, in Josh's Glasses, Settings > Phone access."
                    else " Tell the wearer that $HELPER can set Location to Allow all the time, in Super Twila's Settings > Phone access."
                } else ""
        return fix to ""
    }

    override suspend fun weather(town: String): HandsetDone {
        val latitude: Double
        val longitude: Double
        val name: String?
        if (town.isEmpty()) {
            val (fix, why) = whereNow(WEATHER_STALE_MS)
            if (fix == null) return HandsetDone("$why Or the wearer can name a town.", failed = true)
            latitude = fix.latitude
            longitude = fix.longitude
            name = addressAt(fix)?.let(::townOf)
        } else {
            val found = townNamed(town) ?: return HandsetDone("The phone found no place called $town. Ask the wearer for the town and state.", failed = true)
            latitude = found.latitude
            longitude = found.longitude
            name = townOf(found) ?: town
        }
        return try {
            HandsetDone(withContext(Dispatchers.IO) { Weather().at(latitude, longitude, name) })
        } catch (e: NoForecast) {
            log.add("Weather: ${e.message}")
            HandsetDone(e.message.orEmpty(), failed = true)
        }
    }

    private fun townOf(a: Address): String? =
        (a.locality ?: a.subAdminArea)?.let { listOfNotNull(it, a.adminArea).joinToString(", ") }

    /** The place called [town], the nearest one to the phone when several are: there is a Topsham in Vermont too. */
    private suspend fun townNamed(town: String): Address? {
        // The last place known is near enough to choose by, and quick.
        val here = if (context.allows(Manifest.permission.ACCESS_FINE_LOCATION) || context.allows(Manifest.permission.ACCESS_COARSE_LOCATION)) position.fix() else null
        val near = here?.let { places(town, it) }.orEmpty().ifEmpty { places(town, null) }.filter { it.hasLatitude() && it.hasLongitude() }
        if (here == null) return near.firstOrNull()
        return near.minByOrNull {
            FloatArray(1).also { d -> Location.distanceBetween(here.latitude, here.longitude, it.latitude, it.longitude, d) }[0]
        }
    }

    /** The places called [town], only those within a few hours' drive of [near] when given. */
    private suspend fun places(town: String, near: Location?): List<Address> {
        if (!Geocoder.isPresent()) return emptyList()
        val geocoder = Geocoder(context, Locale.US)
        val south = near?.let { (it.latitude - NEAR_DEGREES).coerceAtLeast(-90.0) }
        val north = near?.let { (it.latitude + NEAR_DEGREES).coerceAtMost(90.0) }
        val west = near?.let { (it.longitude - NEAR_DEGREES).coerceAtLeast(-180.0) }
        val east = near?.let { (it.longitude + NEAR_DEGREES).coerceAtMost(180.0) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return withTimeoutOrNull(GEOCODE_MS) {
                suspendCancellableCoroutine { done ->
                    val listener = object : Geocoder.GeocodeListener {
                        override fun onGeocode(addresses: MutableList<Address>) { if (done.isActive) done.resume(addresses.toList()) }
                        override fun onError(errorMessage: String?) { if (done.isActive) done.resume(emptyList()) }
                    }
                    if (south != null && west != null && north != null && east != null) {
                        geocoder.getFromLocationName(town, MAX_PLACES, south, west, north, east, listener)
                    } else {
                        geocoder.getFromLocationName(town, MAX_PLACES, listener)
                    }
                }
            }.orEmpty()
        }
        @Suppress("DEPRECATION")
        return withContext(Dispatchers.IO) {
            runCatching {
                if (south != null && west != null && north != null && east != null) {
                    geocoder.getFromLocationName(town, MAX_PLACES, south, west, north, east)
                } else {
                    geocoder.getFromLocationName(town, MAX_PLACES)
                }
            }.getOrNull().orEmpty()
        }
    }

    override fun status(): HandsetDone {
        val battery = context.getSystemService(BatteryManager::class.java)
        val level = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
        val charging = battery?.isCharging == true
        val net = context.getSystemService(ConnectivityManager::class.java)?.let { it.getNetworkCapabilities(it.activeNetwork) }
        val online = when {
            net == null || !net.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> "no internet"
            net.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "on Wi-Fi"
            net.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "on mobile data"
            else -> "online"
        }
        val sound = when (context.getSystemService(AudioManager::class.java)?.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> "silent"
            AudioManager.RINGER_MODE_VIBRATE -> "on vibrate"
            else -> "ringing"
        }
        val quiet = context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter
            ?.let { it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN } == true
        val power = if (level == null) "battery unknown" else "battery $level%${if (charging) ", charging" else ""}"
        return HandsetDone("The phone: $power, $online, $sound${if (quiet) ", Do not disturb on" else ""}.")
    }

    override suspend fun calendar(from: Int, days: Int): HandsetDone = withContext(Dispatchers.IO) {
        if (!context.allows(Manifest.permission.READ_CALENDAR)) {
            return@withContext HandsetDone(notAllowed("read the calendar", "Calendar"), failed = true)
        }
        val zone = ZoneId.systemDefault()
        val first = LocalDate.now().plusDays(from.toLong())
        val start = first.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = first.plusDays(days.toLong()).atStartOfDay(zone).toInstant().toEpochMilli()
        val uri = Instances.CONTENT_URI.buildUpon().also { ContentUris.appendId(it, start); ContentUris.appendId(it, end) }.build()
        val events = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(Instances.TITLE, Instances.BEGIN, Instances.END, Instances.ALL_DAY, Instances.EVENT_LOCATION),
                "${Instances.VISIBLE} = 1 AND (${Instances.STATUS} IS NULL OR ${Instances.STATUS} != ${Events.STATUS_CANCELED})" +
                    " AND (${Instances.SELF_ATTENDEE_STATUS} IS NULL OR ${Instances.SELF_ATTENDEE_STATUS} != ${Attendees.ATTENDEE_STATUS_DECLINED})",
                null, "${Instances.BEGIN} ASC",
            )?.use { c ->
                buildList {
                    while (size < MAX_EVENTS && c.moveToNext()) {
                        val title = c.getString(0)?.takeIf { it.isNotBlank() } ?: "(no title)"
                        val allDay = c.getInt(3) != 0
                        // An all-day event is stored at midnight UTC.
                        val at = Instant.ofEpochMilli(c.getLong(1)).atZone(if (allDay) ZoneOffset.UTC else zone)
                        val until = Instant.ofEpochMilli(c.getLong(2)).atZone(zone)
                        val day = at.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH))
                        val time = if (allDay) "all day" else at.format(HOUR) + " to " + until.format(HOUR)
                        val place = c.getString(4)?.takeIf { it.isNotBlank() }?.let { " at $it" }.orEmpty()
                        add("$day, $time: $title$place")
                    }
                }
            }.orEmpty()
        }.getOrElse { return@withContext HandsetDone("The calendar could not be read: ${it.message}.", failed = true) }
        val span = when {
            days == 1 && from == 0 -> "today"
            days == 1 && from == 1 -> "tomorrow"
            else -> "those days"
        }
        HandsetDone(events.joinToString("\n").ifEmpty { "Nothing on the calendar $span." })
    }

    /** The street address of [fix], in the phone's language, when the phone's geocoder knows it. */
    private suspend fun address(fix: Location): String? {
        val found = addressAt(fix)
        return found?.getAddressLine(0) ?: found?.run { listOfNotNull(thoroughfare, locality, countryName).joinToString(", ") }?.ifEmpty { null }
    }

    private suspend fun addressAt(fix: Location): Address? {
        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(context, Locale.getDefault())
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            withTimeoutOrNull(GEOCODE_MS) {
                suspendCancellableCoroutine { done ->
                    geocoder.getFromLocation(fix.latitude, fix.longitude, 1, object : Geocoder.GeocodeListener {
                        override fun onGeocode(addresses: MutableList<Address>) { if (done.isActive) done.resume(addresses.firstOrNull()) }
                        override fun onError(errorMessage: String?) { if (done.isActive) done.resume(null) }
                    })
                }
            }
        } else {
            @Suppress("DEPRECATION")
            withContext(Dispatchers.IO) { runCatching { geocoder.getFromLocation(fix.latitude, fix.longitude, 1)?.firstOrNull() }.getOrNull() }
        }
    }

    @SuppressLint("MissingPermission") // checked with allows()
    private fun inCall(): Boolean = context.allows(Manifest.permission.READ_PHONE_STATE) &&
        runCatching { context.getSystemService(TelecomManager::class.java)?.isInCall == true }.getOrDefault(false)

    private companion object {
        // Calls to these go only from the phone's own dialer.
        val EMERGENCY_NUMBERS = setOf("911", "112", "999", "000", "111", "110", "119")
        const val FIX_MS = 8_000L
        const val STALE_MS = 15 * 60_000L
        const val WEATHER_STALE_MS = 6 * 60 * 60_000L // a forecast covers miles, so an older place will do
        const val GEOCODE_MS = 5_000L
        const val MAX_EVENTS = 25
        const val MAX_PLACES = 5
        const val NEAR_DEGREES = 3.0
        val HOUR: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
        val INCOMING = setOf(
            CallLog.Calls.INCOMING_TYPE, CallLog.Calls.MISSED_TYPE, CallLog.Calls.REJECTED_TYPE, CallLog.Calls.VOICEMAIL_TYPE,
        )
        const val MAX_TEXTS = 6
        const val TOLD_MS = 2 * 60_000L

        fun notAllowed(what: String, switch: String): String = notAllowed(JOSH, what, switch)

        /** "today 2:02 PM", "yesterday 9:30 AM" or "Mon 9 Nov 2:02 PM", as the model reads a time. */
        fun clock(time: Long): String {
            val at = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
            val day = at.toLocalDate()
            val today = LocalDate.now()
            val hour = at.format(HOUR)
            return when (day) {
                today -> "today $hour"
                today.minusDays(1) -> "yesterday $hour"
                else -> at.format(DateTimeFormatter.ofPattern("EEE d MMM h:mm a", Locale.US))
            }
        }
    }
}

/** A pick that named no one number, as a call asked for by voice that didn't go. */
private val Pick.Not.outcome: Dialed.Outcome
    get() = when (why) {
        Miss.NO_CONTACTS -> Dialed.Outcome.NO_CONTACTS
        Miss.NOT_FOUND -> Dialed.Outcome.NOT_FOUND
        Miss.SEVERAL_PEOPLE -> Dialed.Outcome.SEVERAL_PEOPLE
        Miss.SEVERAL_NUMBERS -> Dialed.Outcome.SEVERAL_NUMBERS
        Miss.NO_SUCH_NUMBER -> Dialed.Outcome.NO_SUCH_NUMBER
    }
