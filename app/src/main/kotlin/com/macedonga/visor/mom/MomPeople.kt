package com.macedonga.visor.mom

import android.Manifest
import android.content.Context
import android.provider.CallLog
import com.macedonga.visor.core.assistant.HELPER
import com.macedonga.visor.phone.ContactFinder
import com.macedonga.visor.phone.ContactNumber
import com.macedonga.visor.phone.Pick
import com.macedonga.visor.phone.isPhoneNumber
import com.macedonga.visor.ui.allows
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Someone she calls or texts. [text] is null when none of their numbers takes texts. */
data class Person(val name: String, val call: String, val text: String?)

/**
 * The people on her Call or text screen: Josh first, then her starred contacts; with none starred, those she talks with
 * most ([called], most first). Each once, with one number to call and one to text.
 */
fun familyOf(josh: ContactNumber?, starred: List<ContactNumber>, called: List<ContactNumber>): List<Person> {
    val people = LinkedHashMap<String, Person>()
    fun add(numbers: List<ContactNumber>) {
        val person = personOf(numbers) ?: return
        val known = people.values.any { it.name.equals(person.name, ignoreCase = true) || sameNumber(it.call, person.call) }
        if (!known && people.size < MOST) people[person.name] = person
    }
    // Josh with all his starred numbers when he is starred, so the one that takes texts is found.
    if (josh != null) add(listOf(josh) + starred.filter { it.contact == josh.contact && it.contact != 0L })
    val rest = starred.groupBy { it.contact }.values.toList()
    if (rest.isNotEmpty()) rest.forEach(::add) else called.take(MOST_CALLED).forEach { add(listOf(it)) }
    return people.values.toList()
}

private fun personOf(numbers: List<ContactNumber>): Person? {
    val first = numbers.firstOrNull() ?: return null
    val call = numbers.firstOrNull { it.primary } ?: numbers.firstOrNull { it.kind == MOBILE } ?: first
    val text = listOf(call).plus(numbers).firstOrNull { it.kind == MOBILE } ?: call.takeIf { it.kind !in LANDLINES }
    return Person(call.name, call.number, text?.number)
}

private fun sameNumber(a: String, b: String): Boolean {
    fun tail(s: String) = s.filter { it.isDigit() }.takeLast(9)
    return tail(a).isNotEmpty() && tail(a) == tail(b)
}

private const val MOBILE = "mobile"
private val LANDLINES = setOf("home", "work")
private const val MOST = 8
private const val MOST_CALLED = 4

/** Reads her people from the phone's own contacts and call history: nothing to set up in Super Twila itself. */
@Singleton
class MomPeople @Inject constructor(@ApplicationContext private val context: Context, private val contacts: ContactFinder) {

    suspend fun all(): List<Person> = withContext(Dispatchers.IO) {
        if (!context.allows(Manifest.permission.READ_CONTACTS)) return@withContext emptyList()
        familyOf(helper(), contacts.starred(), called())
    }

    /** Josh as she has him in her contacts, or null. */
    suspend fun josh(): Person? = withContext(Dispatchers.IO) { familyOf(helper(), emptyList(), emptyList()).firstOrNull() }

    private fun helper(): ContactNumber? = (contacts.pick(HELPER, "", strict = true) as? Pick.One)?.number

    /** The saved contacts of her last few months of calls, most calls first. */
    private fun called(): List<ContactNumber> {
        if (!context.allows(Manifest.permission.READ_CALL_LOG)) return emptyList()
        val calls = runCatching {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME),
                "${CallLog.Calls.DATE} > ? AND ${CallLog.Calls.TYPE} IN (${CallLog.Calls.INCOMING_TYPE}, ${CallLog.Calls.OUTGOING_TYPE}, ${CallLog.Calls.MISSED_TYPE})",
                arrayOf((System.currentTimeMillis() - RECENT_MS).toString()), null,
            )?.use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val number = c.getString(0)?.takeIf(::isPhoneNumber) ?: continue
                        val name = c.getString(1)?.takeIf { it.isNotBlank() } ?: continue
                        add(ContactNumber(0, name, number, "", false))
                    }
                }
            }
        }.getOrNull().orEmpty()
        return calls.groupBy { it.name }.values.sortedByDescending { it.size }.map { it.first() }
    }

    private companion object {
        const val RECENT_MS = 90L * 24 * 60 * 60_000
    }
}
