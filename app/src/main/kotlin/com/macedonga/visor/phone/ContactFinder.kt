package com.macedonga.visor.phone

import android.Manifest
import android.content.Context
import android.provider.ContactsContract.CommonDataKinds.Nickname
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.PhoneLookup
import android.net.Uri
import com.macedonga.visor.core.assistant.HELPER
import com.macedonga.visor.ui.allows
import dagger.hilt.android.qualifiers.ApplicationContext
import java.text.Normalizer
import javax.inject.Inject
import javax.inject.Singleton

/** One of a contact's numbers. [kind] is mobile, home, work, the contact's own label, or empty. */
data class ContactNumber(val contact: Long, val name: String, val number: String, val kind: String, val primary: Boolean) {
    /** "Anna Rossi, mobile", as the model says it. */
    val label: String get() = if (kind.isEmpty()) name else "$name, $kind"
}

/** Why a request names no one number. */
enum class Miss { NO_CONTACTS, NOT_FOUND, SEVERAL_PEOPLE, SEVERAL_NUMBERS, NO_SUCH_NUMBER }

/** The one number a request names, or the words for the model when there is none or several. */
sealed interface Pick {
    data class One(val number: ContactNumber) : Pick

    /**
     * Nothing to dial or text: [ask] when the wearer only has to choose. [name] is the contact's when one was found;
     * [choices] the names of the people, or the kinds of the numbers, to choose from.
     */
    data class Not(val text: String, val ask: Boolean, val why: Miss, val name: String = "", val choices: List<String> = emptyList()) : Pick
}

/** Finds the number the wearer means by a contact's name, as they say it to the glasses. */
@Singleton
class ContactFinder @Inject constructor(@ApplicationContext private val context: Context) {

    /**
     * The number [who] names: a number as it is, else a contact by name or nickname, narrowed by [kind]. A contact whose
     * whole name, or a whole word of it, is [who] comes before one whose name only starts with it; [strict] leaves those out.
     */
    fun pick(who: String, kind: String, strict: Boolean = false): Pick {
        if (isPhoneNumber(who)) return Pick.One(ContactNumber(0, who, who.filter { it.isDigit() || it == '+' }, "", false))
        if (!context.allows(Manifest.permission.READ_CONTACTS)) return Pick.Not(NO_CONTACTS, false, Miss.NO_CONTACTS)
        // "My son" is saved as "son", if at all: no one's name starts with "my".
        val name = who.trim().replaceFirst(OWNER, "").ifEmpty { who.trim() }
        val people = runCatching { people(name, strict) }.getOrDefault(emptyList())
        if (people.isEmpty()) {
            return Pick.Not("No contact matches \"$who\". Ask the wearer for the name as it is saved on the phone, or the number.", false, Miss.NOT_FOUND)
        }
        val person = people.singleOrNull()
            ?: return Pick.Not(
                "Several contacts match \"$who\": ${people.take(MAX_LISTED).joinToString("; ") { it.first().name }}. " +
                    "Ask the wearer which one, then try again with the full name.",
                true, Miss.SEVERAL_PEOPLE, choices = people.take(MAX_LISTED).map { it.first().name },
            )
        val found = person.first().name
        val numbers = person.distinctBy { digits(it.number) }
        val wanted = if (kind.isEmpty()) numbers else numbers.filter { it.kind.equals(kind, ignoreCase = true) }
        val chosen = wanted.singleOrNull()
            ?: wanted.singleOrNull { it.primary }
            // With no kind said, the one mobile number is the one people mean.
            ?: (if (kind.isEmpty()) numbers.singleOrNull { it.kind == MOBILE } else null)
        if (chosen != null) return Pick.One(chosen)
        val listed = numbers.joinToString("; ") { "${it.kind.ifEmpty { "number" }} ${it.number}" }
        val lead = if (wanted.isEmpty()) "$found has no $kind number" else "$found has several numbers"
        // The kinds to choose by, when saying one picks one number.
        val among = if (wanted.isEmpty()) numbers else wanted
        val kinds = among.map { it.kind }.takeIf { k -> k.none { it.isEmpty() } && k.distinct().size == k.size }.orEmpty()
        return Pick.Not(
            "$lead: $listed. Ask the wearer which one, then try again with that number.",
            true, if (wanted.isEmpty()) Miss.NO_SUCH_NUMBER else Miss.SEVERAL_NUMBERS, found, kinds,
        )
    }

    /**
     * The people [name] means, each with their numbers: whose whole name it is, else who have it as a whole word in their
     * name, else (unless [strict]) whose name starts with it; with none of those, whose nickname it is.
     */
    private fun people(name: String, strict: Boolean): List<List<ContactNumber>> {
        val found = byName(name).groupBy { it.contact }.values.toList()
        val q = words(name)
        val exact = found.filter { words(it.first().name) == q }
        val word = found.filter { " ${words(it.first().name)} ".contains(" $q ") }
        val named = exact.ifEmpty { word }.ifEmpty { if (strict) emptyList() else found }
        return named.ifEmpty { byNickname(name).groupBy { it.contact }.values.toList() }
    }

    /** Every number of [person]'s contact, or the one number itself. */
    fun numbersOf(person: ContactNumber): List<String> =
        if (person.contact == 0L) listOf(person.number)
        else runCatching { numbers(Phone.CONTENT_URI, "${Phone.CONTACT_ID} = ${person.contact}", null).map { it.number } }.getOrDefault(listOf(person.number))

    /** The contact's name for [number], or null when none has it. */
    fun nameOf(number: String): String? {
        if (!context.allows(Manifest.permission.READ_CONTACTS)) return null
        return runCatching {
            context.contentResolver.query(
                Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number)), arrayOf(PhoneLookup.DISPLAY_NAME), null, null, null,
            )?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /** Every number of the contacts starred in the phone's Contacts app. */
    fun starred(): List<ContactNumber> {
        if (!context.allows(Manifest.permission.READ_CONTACTS)) return emptyList()
        return runCatching { numbers(Phone.CONTENT_URI, "${Phone.STARRED} = 1", null) }.getOrDefault(emptyList())
    }

    private fun byName(who: String): List<ContactNumber> =
        numbers(Uri.withAppendedPath(Phone.CONTENT_FILTER_URI, Uri.encode(who)), null, null)

    private fun byNickname(who: String): List<ContactNumber> {
        val ids = context.contentResolver.query(
            Data.CONTENT_URI, arrayOf(Data.CONTACT_ID), "${Data.MIMETYPE} = ? AND ${Nickname.NAME} LIKE ?",
            arrayOf(Nickname.CONTENT_ITEM_TYPE, who.trim()), null,
        )?.use { c -> buildSet { while (c.moveToNext()) add(c.getLong(0)) } }.orEmpty()
        if (ids.isEmpty()) return emptyList()
        return numbers(Phone.CONTENT_URI, "${Phone.CONTACT_ID} IN (${ids.joinToString(",")})", null)
    }

    private fun numbers(uri: Uri, selection: String?, args: Array<String>?): List<ContactNumber> =
        context.contentResolver.query(
            uri, arrayOf(Phone.CONTACT_ID, Phone.DISPLAY_NAME, Phone.NUMBER, Phone.TYPE, Phone.LABEL, Phone.IS_SUPER_PRIMARY),
            selection, args, "${Phone.STARRED} DESC, ${Phone.DISPLAY_NAME} ASC",
        )?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val number = c.getString(2)?.takeIf { it.isNotBlank() } ?: continue
                    add(ContactNumber(c.getLong(0), c.getString(1).orEmpty(), number, kindOf(c.getInt(3), c.getString(4)), c.getInt(5) != 0))
                }
            }
        }.orEmpty()

    private companion object {
        const val MOBILE = "mobile"
        const val MAX_LISTED = 6
        const val NO_CONTACTS = "Super Twila may not read the phone's contacts yet. Tell the wearer that $HELPER can turn on " +
            "Contacts in Super Twila's Settings > Phone access, and that until then she can say the number."
        val OWNER = Regex("^(?:my|our|the)\\s+", RegexOption.IGNORE_CASE)
        val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")

        fun kindOf(type: Int, label: String?): String = when (type) {
            Phone.TYPE_MOBILE -> MOBILE
            Phone.TYPE_HOME -> "home"
            Phone.TYPE_WORK, Phone.TYPE_WORK_MOBILE -> "work"
            Phone.TYPE_CUSTOM -> label?.trim().orEmpty().lowercase()
            else -> "other"
        }

        fun digits(s: String) = s.filter { it.isDigit() }.takeLast(9)

        fun plain(s: String) = Normalizer.normalize(s.trim(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()

        /** Letters and digits only, one space between words: "Josh (son)" is "josh son". */
        fun words(s: String) = plain(s).replace(NOT_WORD, " ").trim()
    }
}

/** [s] is a phone number as said or typed: three digits or more, and nothing but digits and their punctuation. */
fun isPhoneNumber(s: String): Boolean = s.count { it.isDigit() } >= 3 && s.all { it.isDigit() || it in "+ -()./" }
