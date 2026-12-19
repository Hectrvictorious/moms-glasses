package com.hectrvictorious.rehearse.landing

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.GZIPInputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

// The Landing's sealing, as its phone app does it (site/app.js in Hectrvictorious/the-landing): AES-256-GCM with the
// key from the link that set the device up, the envelope's clear fields bound in as additional data, and long
// messages cut into parts of 2700 bytes so each relay message stays under 4 KB.

/** The Landing's key: 32 bytes, written as 43 base64url letters. */
class LandingKey private constructor(val raw: String, private val bytes: ByteArray) {
    /** Names the key in every envelope, so one sealed with another key is passed over unopened. */
    val fp: String = hex(sha256(bytes)).take(8)

    /** The relay topic the devices share. */
    val topic: String = "tl" + hex(sha256(("topic:$raw").encodeToByteArray())).take(22)

    internal fun secret() = SecretKeySpec(bytes, "AES")

    override fun equals(other: Any?): Boolean = other is LandingKey && other.raw == raw

    override fun hashCode(): Int = raw.hashCode()

    // Never the key itself, so it can't reach a log by accident.
    override fun toString(): String = "LandingKey($fp)"

    companion object {
        private val IN_LINK = Regex("join=([A-Za-z0-9_-]{43})(?![A-Za-z0-9_-])")
        private val ALONE = Regex("^\\s*([A-Za-z0-9_-]{43})\\s*$")

        /** The key in a link that ends "#join=…", or the key on its own; null for anything else. */
        fun from(text: String): LandingKey? {
            // Copied links can come percent-encoded. Only the key's letters matter, so a '+' read as a space is harmless.
            val s = runCatching { URLDecoder.decode(text, "UTF-8") }.getOrDefault(text)
            // The boat app's family link has a key of the same shape: it isn't The Landing's.
            if ("swans-island-boat" in s) return null
            val raw = (IN_LINK.find(s) ?: ALONE.find(s))?.groupValues?.get(1) ?: return null
            val bytes = runCatching { b64d(raw) }.getOrNull() ?: return null
            return if (bytes.size == 32) LandingKey(raw, bytes) else null
        }
    }
}

/** One sealed part, as the relay and the editions branch carry it. [k] is "o" for a tap, "s" for an edition. */
class Envelope(
    val fp: String, val id: String, val k: String, val ts: Long, val g: String, val i: Int, val n: Int, val iv: String, val ct: String,
) {
    fun json(): JsonObject = JsonObject(
        linkedMapOf(
            "v" to JsonPrimitive(1), "fp" to JsonPrimitive(fp), "id" to JsonPrimitive(id), "k" to JsonPrimitive(k),
            "ts" to JsonPrimitive(ts), "g" to JsonPrimitive(g), "i" to JsonPrimitive(i), "n" to JsonPrimitive(n),
            "iv" to JsonPrimitive(iv), "ct" to JsonPrimitive(ct),
        ),
    )

    /** What it says in the clear is bound to what it holds, so nobody can relabel or reorder the parts. */
    internal fun aad(): ByteArray = listOf("L1", fp, id, k, ts.toString(), g, i.toString(), n.toString()).joinToString("|").encodeToByteArray()

    companion object {
        /** An envelope for [key], checked as the phone app checks one; null for anything else. */
        fun read(o: JsonObject, key: LandingKey): Envelope? {
            fun str(name: String) = (o[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun whole(name: String): Long? = (o[name] as? JsonPrimitive)?.takeIf { !it.isString }?.let { p ->
                p.longOrNull ?: p.content.toDoubleOrNull()?.takeIf { it == Math.floor(it) && !it.isInfinite() }?.toLong()
            }
            if ((o["v"] as? JsonPrimitive)?.intOrNull != 1 || str("fp") != key.fp) return null
            val k = str("k")?.takeIf { it == "o" || it == "s" } ?: return null
            val g = str("g")?.takeIf { it.length in 8..40 } ?: return null
            val ts = whole("ts") ?: return null
            val i = whole("i")?.toInt() ?: return null
            val n = whole("n")?.toInt() ?: return null
            if (n !in 1..400 || i !in 0 until n || str("id") != "$g.$i") return null
            val iv = str("iv") ?: return null
            val ct = str("ct")?.takeIf { it.length <= 8000 } ?: return null
            return Envelope(key.fp, "$g.$i", k, ts, g, i, n, iv, ct)
        }
    }
}

object Seal {
    /** Payload bytes per part. */
    const val CHUNK = 2700

    private val random = SecureRandom()

    /** [bytes] sealed as group [g] of kind [k]: one envelope per [CHUNK] bytes, at least one. */
    fun group(key: LandingKey, k: String, bytes: ByteArray, g: String, ts: Long): List<Envelope> {
        val n = maxOf(1, (bytes.size + CHUNK - 1) / CHUNK)
        return (0 until n).map { i -> part(key, k, bytes.copyOfRange(i * CHUNK, minOf(bytes.size, (i + 1) * CHUNK)), g, i, n, ts) }
    }

    private fun part(key: LandingKey, k: String, bytes: ByteArray, g: String, i: Int, n: Int, ts: Long): Envelope {
        val iv = ByteArray(12).also(random::nextBytes)
        val bare = Envelope(key.fp, "$g.$i", k, ts, g, i, n, "", "")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key.secret(), GCMParameterSpec(128, iv))
        cipher.updateAAD(bare.aad())
        return Envelope(key.fp, bare.id, k, ts, g, i, n, b64e(iv), b64e(cipher.doFinal(bytes)))
    }

    /** What one envelope holds; throws when it doesn't open with [key]. */
    fun open(key: LandingKey, e: Envelope): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key.secret(), GCMParameterSpec(128, b64d(e.iv)))
        cipher.updateAAD(e.aad())
        return cipher.doFinal(b64d(e.ct))
    }

    /** A whole group's bytes, its parts in order; throws when one doesn't open. */
    fun openGroup(key: LandingKey, parts: List<Envelope>): ByteArray {
        val out = ByteArrayOutputStream()
        parts.sortedBy { it.i }.forEach { out.write(open(key, it)) }
        return out.toByteArray()
    }

    fun gunzip(bytes: ByteArray): ByteArray = GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }
}

/** [n] random bytes as base64url, as the phone app makes its ids: 12 bytes for a tap, 15 for a new document. */
fun rid(n: Int): String = b64e(ByteArray(n).also(SecureRandom()::nextBytes))

internal fun b64e(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

internal fun b64d(text: String): ByteArray = Base64.getUrlDecoder().decode(text.trim().trimEnd('='))

internal fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

internal fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

/** A whole number in JSON, or null. */
internal fun JsonPrimitive.wholeOrNull(): Long? = if (isString) null else longOrNull ?: content.toDoubleOrNull()?.takeIf { it == Math.floor(it) }?.toLong()

/** An int in JSON, or null. */
internal fun JsonObject.intAt(name: String): Int? = runCatching { this[name]?.jsonPrimitive?.int }.getOrNull()
