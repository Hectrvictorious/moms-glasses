package com.macedonga.visor.notify

import android.Manifest
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.Telephony
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.core.settings.DriveObject
import com.macedonga.visor.core.settings.GlassesContact
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.core.settings.PushObject
import com.macedonga.visor.core.settings.TYPE_CONTACT
import com.macedonga.visor.core.settings.contactObject
import com.macedonga.visor.core.settings.contactsNamespace
import com.macedonga.visor.core.settings.shapeOf
import com.macedonga.visor.core.settings.shareUnit
import com.macedonga.visor.core.settings.sharedAtOf
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.ui.allows
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The phone's address book in the glasses' contacts_native: one object
 * per Android contact id, with every number that has a normalised form and when the wearer last texted or called it.
 * Synced on each connection and whenever the address book changes.
 */
@Singleton
class PhoneContacts @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connection: GlassesConnection,
    private val settings: GlassesSettings,
    private val log: EventLog,
) {
    private val running = Mutex()
    private var pending: Job? = null

    // Milliseconds per unit of the glasses' share times, from the Meta app's own lists on them; looked at once a run.
    @Volatile
    private var msPerUnit: Long? = null

    fun start(scope: CoroutineScope) {
        scope.launch {
            connection.state.map { it.link == LinkState.READY }.distinctUntilChanged().collect { ready ->
                if (ready) later(scope, FIRST_DELAY_MS)
            }
        }
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = later(scope, CHANGE_DELAY_MS)
        }
        runCatching { context.contentResolver.registerContentObserver(ContactsContract.Contacts.CONTENT_URI, true, observer) }
        scope.coroutineContext.job.invokeOnCompletion { runCatching { context.contentResolver.unregisterContentObserver(observer) } }
    }

    @Synchronized
    private fun later(scope: CoroutineScope, ms: Long) {
        pending?.cancel()
        pending = scope.launch {
            delay(ms)
            log.add("Contacts: " + sync())
        }
    }

    suspend fun sync(): String = running.withLock {
        if (!context.allows(Manifest.permission.READ_CONTACTS)) return "no contacts permission"
        if (connection.state.value.link != LinkState.READY) return "not connected"
        val namespace = contactsNamespace("native")
        val objects = settings.readNamespace(namespace) ?: return "no answer from the glasses"
        val unit = msPerUnit ?: metaLists(objects).also { msPerUnit = it }
        val mine = withContext(Dispatchers.IO) { read(unit) }
        val held = objects.filter { it.type == TYPE_CONTACT && !it.deleted }.associate { it.uri to it.bytes }
        val changed = mine.map(::contactObject).filter { !held[it.uri].contentEquals(it.data) }
        val gone = held.keys - mine.map { it.id }.toSet()
        val push = changed + gone.map { PushObject(it, TYPE_CONTACT, ByteArray(0), deleted = true) }
        push.chunked(BATCH).forEach { settings.readNamespace(namespace, it) }
        "${mine.size} on the phone (${mine.count { it.sharedAt > 0 }} texted or called), ${held.size} on the glasses, ${changed.size} sent, ${gone.size} removed"
    }

    /**
     * What the Meta app left in the glasses' contact lists, said once in the log as counts and layouts (no numbers or
     * texts), and the unit its share times use. [native] is contacts_native as just read.
     */
    private suspend fun metaLists(native: List<DriveObject>): Long {
        val times = mutableListOf<Long>()
        val said = mutableListOf<String>()
        val lists = listOf("native" to native) + META_PROVIDERS.map { it to settings.readNamespace(contactsNamespace(it)).orEmpty() }
        for ((provider, all) in lists) {
            val objects = all.filter { !it.deleted }
            val theirs = if (provider == "native") objects.filter { it.type != TYPE_CONTACT } else objects
            if (theirs.isEmpty()) continue
            val dated = theirs.filter { it.type == TYPE_CONTACT }.mapNotNull { sharedAtOf(it.bytes) }.filter { it > 0 }
            times += dated
            said += "$provider " + theirs.groupingBy { it.type }.eachCount().entries.joinToString { "${it.value} ${it.key}" } +
                (if (dated.isEmpty()) "" else ", ${dated.size} dated") +
                theirs.distinctBy { it.type }.joinToString("") { "; a ${it.type} is " + shapeOf(it.bytes) }
        }
        val unit = shareUnit(times)
        log.add(
            ("Contacts: the Meta app's lists on the glasses: " + said.ifEmpty { listOf("none") }.joinToString(" | ")).take(LOG_MAX) +
                "; share times go in " + if (unit == 1L) "milliseconds" else "seconds",
        )
        return unit
    }

    // When the wearer last texted (one to one) or called each number, by E.164.
    private fun lastTalked(): Map<String, Long> {
        val country = context.getSystemService(TelephonyManager::class.java)?.simCountryIso?.uppercase(Locale.ROOT)?.ifEmpty { null }
            ?: Locale.getDefault().country
        val last = HashMap<String, Long>()
        fun seen(number: String?, at: Long) {
            val key = number?.takeIf { it.isNotBlank() }?.let { PhoneNumberUtils.formatNumberToE164(it, country) } ?: return
            if (at > (last[key] ?: 0L)) last[key] = at
        }
        if (context.allows(Manifest.permission.READ_SMS)) runCatching {
            val canonical = HashMap<Long, String>()
            context.contentResolver.query(CANONICAL_ADDRESSES, arrayOf("_id", "address"), null, null, null)?.use { c ->
                while (c.moveToNext()) canonical[c.getLong(0)] = c.getString(1).orEmpty()
            }
            context.contentResolver.query(THREADS, arrayOf(Telephony.Threads.DATE, Telephony.Threads.RECIPIENT_IDS), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val ids = c.getString(1).orEmpty().trim().split(' ')
                    if (ids.size == 1) seen(canonical[ids[0].toLongOrNull()], c.getLong(0))
                }
            }
        }
        if (context.allows(Manifest.permission.READ_CALL_LOG)) runCatching {
            context.contentResolver.query(CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE), null, null, null)?.use { c ->
                while (c.moveToNext()) seen(c.getString(0), c.getLong(1))
            }
        }
        return last
    }

    // Phone rows with a contact id, a name and a normalised number, each dated by the last text or call with it.
    private fun read(unit: Long): List<GlassesContact> {
        val talked = lastTalked()
        val byId = LinkedHashMap<String, GlassesContact>()
        val columns = arrayOf(Phone.CONTACT_ID, Phone.DISPLAY_NAME, Phone.NORMALIZED_NUMBER, Phone.TYPE, Phone.LABEL, Phone.STARRED)
        context.contentResolver.query(Phone.CONTENT_URI, columns, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)?.takeIf { it.isNotBlank() } ?: continue
                val name = c.getString(1)?.takeIf { it.isNotBlank() } ?: continue
                val number = c.getString(2)?.takeIf { it.isNotBlank() } ?: continue
                val type = c.getInt(3)
                val label = (if (type == Phone.TYPE_CUSTOM) c.getString(4) else Phone.getTypeLabel(context.resources, type, "")?.toString())
                    .orEmpty().ifBlank { "phone" }
                val n = GlassesContact.Number(typeCode(type), callingCode(number), label, number)
                val old = byId[id]
                byId[id] = old?.copy(numbers = (old.numbers + n).distinctBy { it.number })
                    ?: GlassesContact(id, name, listOf(n), favorite = c.getInt(5) != 0)
            }
        }
        return byId.values.map { c -> c.copy(sharedAt = (c.numbers.maxOfOrNull { talked[it.number] ?: 0L } ?: 0L) / unit) }
    }

    private companion object {
        const val FIRST_DELAY_MS = 10_000L
        const val CHANGE_DELAY_MS = 5_000L
        const val BATCH = 100
        const val LOG_MAX = 1500
        val META_PROVIDERS = listOf("instagram", "messenger", "whats_app")
        val THREADS: Uri = Telephony.Threads.CONTENT_URI.buildUpon().appendQueryParameter("simple", "true").build()
        val CANONICAL_ADDRESSES: Uri = Uri.parse("content://mms-sms/canonical-addresses")

        // Android's phone type to the glasses': home 1, mobile 2, work 0, anything else 3.
        fun typeCode(type: Int) = when (type) {
            Phone.TYPE_HOME -> 1
            Phone.TYPE_MOBILE -> 2
            Phone.TYPE_WORK -> 0
            else -> 3
        }

        // E.164 calling codes are prefix-free: 1 and 7 alone, these two-digit ones, the rest three digits.
        val TWO_DIGIT = ("20 27 30 31 32 33 34 36 39 40 41 43 44 45 46 47 48 49 51 52 53 54 55 56 57 58 " +
            "60 61 62 63 64 65 66 81 82 84 86 90 91 92 93 94 95 98").split(' ').toSet()

        fun callingCode(e164: String): String {
            val d = e164.removePrefix("+")
            if (d.length == e164.length || d.isEmpty()) return ""
            if (d[0] == '1' || d[0] == '7') return d.take(1)
            return d.take(2).takeIf { it in TWO_DIGIT } ?: d.take(3)
        }
    }
}
