package com.macedonga.visor.core.settings

import com.google.flatbuffers.ArrayReadWriteBuf
import com.google.flatbuffers.FlexBuffers
import com.google.flatbuffers.FlexBuffersBuilder
import java.nio.ByteBuffer

/**
 * The glasses' contact store: RLDrive namespaces contacts_native, contacts_whats_app,
 * contacts_messenger and contacts_instagram, objects of type "contact" keyed by the provider's
 * contact id, data a FlexBuffers map as the Meta app writes it. The assistant resolves the senders
 * it announces against it.
 */
data class GlassesContact(
    val id: String,
    val name: String,
    // Each number as the Meta app writes it: type, country code, number, an empty field, label.
    val numbers: List<Number> = emptyList(),
    val favorite: Boolean = false,
    val nicknames: List<String> = emptyList(),
    // When the wearer last texted or called them, in the unit of [shareUnit]; 0 for never. The Display seems to order
    // its share list by it: with every phone contact at 0, the Meta app's old Instagram picks came first.
    val sharedAt: Long = 0,
) {
    // type: 0 work, 1 home, 2 mobile, 3 other.
    data class Number(val type: Int, val countryCode: String, val label: String, val number: String)
}

const val TYPE_CONTACT = "contact"

fun contactsNamespace(provider: String) = "contacts_$provider"

/** One contact as a FlexBuffers map: name, phoneNumbers ("type,cc,number,,label" joined by ";"), ... */
fun encodeContact(c: GlassesContact): ByteArray {
    val b = FlexBuffersBuilder(ByteBuffer.allocate(512), FlexBuffersBuilder.BUILDER_FLAG_SHARE_KEYS)
    val start = b.startMap()
    b.putString("name", c.name)
    b.putString("nicknames", c.nicknames.joinToString(";") { csv(it) })
    b.putString("relationship", "")
    b.putString("phoneNumbers", c.numbers.joinToString(";") { listOf(typeName(it.type), it.countryCode, it.number, "", csv(it.label)).joinToString(",") })
    b.putInt("contactType", 0)
    b.putBoolean("isFavorite", c.favorite)
    b.putString("profilePictureUri", "")
    b.putString("shareableEncryptedChatID", "")
    b.putInt("scoreSharedAt", c.sharedAt)
    b.putBoolean("isE2EE", false)
    b.putString("groupParticipants", "")
    b.endMap(null, start)
    val out = b.finish()
    return ByteArray(out.remaining()).also { out.get(it) }
}

// The Meta app writes the type by name: CUSTOM for anything other than work, home and mobile.
private fun typeName(type: Int) = when (type) { 0 -> "WORK"; 1 -> "HOME"; 2 -> "CELL"; else -> "CUSTOM" }

private fun csv(s: String) = if (s.any { it == ',' || it == ';' || it == '"' }) "\"" + s.replace("\"", "\"\"") + "\"" else s

/** A contact object for [readNamespace]'s push. */
fun contactObject(c: GlassesContact) = PushObject(c.id, TYPE_CONTACT, encodeContact(c))

const val TYPE_CONTACT_RANKS = "contact_ranks"

/** A contact object's scoreSharedAt as the glasses hold it; null when the object does not read as a contact. */
fun sharedAtOf(data: ByteArray): Long? = runCatching {
    root(data).asMap().get("scoreSharedAt").takeIf { it.isInt || it.isUInt || it.isFloat }?.asLong()
}.getOrNull()

/**
 * Milliseconds per unit of scoreSharedAt, judged from the times the Meta app left on the glasses: 1000 when they
 * read as seconds (1973 to 5138), else 1, as Android's own clock counts.
 */
fun shareUnit(times: List<Long>): Long = if ((times.filter { it > 0 }.maxOrNull() ?: 0L) in 100_000_000L until 100_000_000_000L) 1000 else 1

/** A FlexBuffers object's layout without its values: field names, types, sizes and how many digits a number has. */
fun shapeOf(data: ByteArray): String = runCatching { shape(root(data), 0) }.getOrElse { "unreadable, ${data.size} B" }

private fun root(data: ByteArray) = FlexBuffers.getRoot(ArrayReadWriteBuf(data, data.size))

private val FIELD = Regex("[A-Za-z][A-Za-z0-9_]{0,40}")

private fun shape(r: FlexBuffers.Reference, depth: Int): String = when {
    r.isMap -> {
        val m = r.asMap()
        val n = m.size()
        val keys = m.keys()
        when {
            depth > 2 -> "{$n}"
            n <= 16 && (0 until n).all { FIELD.matches(keys.get(it).toString()) } ->
                (0 until n).joinToString(", ", "{", "}") { "${keys.get(it)}: ${shape(m.get(it), depth + 1)}" }
            else -> "{$n x ${if (n > 0) shape(m.get(0), depth + 1) else "?"}}"
        }
    }
    r.isVector -> r.asVector().let { v -> if (depth > 2) "[${v.size()}]" else "[${v.size()} x ${if (v.size() > 0) shape(v.get(0), depth + 1) else "?"}]" }
    r.isString -> "text"
    r.isBlob -> "bytes ${r.asBlob().size()}"
    r.isBoolean -> "bool"
    r.isFloat -> "float"
    r.isInt || r.isUInt -> r.asLong().let { if (it == 0L) "0" else "int of ${it.toString().trimStart('-').length} digits" }
    else -> "type ${r.type}"
}
