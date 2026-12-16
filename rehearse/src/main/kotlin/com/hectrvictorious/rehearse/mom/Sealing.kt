package com.hectrvictorious.rehearse.mom

import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Sealing as Super Twila does it (app/.../bridge/Seal.kt, and bridge/crypto.js on Josh's page): AES-256-GCM with the
 * direction sealed in, a version byte and a 12-byte nonce in front, unpadded base64url. SealingTest holds vectors made by
 * Super Twila's own code.
 */
object Sealing {
    /** Her phone's reports and answers. */
    const val UP = "u"

    /** Josh's asks. */
    const val DOWN = "d"

    /** A picture of her screen, sent as a file. */
    const val FRAME = "f"

    private const val VERSION: Byte = 1
    private const val NONCE = 12
    private const val TAG_BITS = 128
    private val random = SecureRandom()

    fun seal(key: ByteArray, direction: String, plain: String, nonce: ByteArray = ByteArray(NONCE).also(random::nextBytes)): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(label(direction))
        val sealed = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(byteArrayOf(VERSION) + nonce + sealed)
    }

    /** The plain text, or null for anything not sealed with [key] for [direction]. */
    fun open(key: ByteArray, direction: String, text: String): String? = runCatching {
        openBytes(key, direction, Base64.getUrlDecoder().decode(text.trim()))?.toString(Charsets.UTF_8)
    }.getOrNull()

    /** A file sealed as text is, but left as bytes (a picture of her screen): the plain bytes, or null. */
    fun openBytes(key: ByteArray, direction: String, b: ByteArray): ByteArray? = runCatching {
        if (b.size < 1 + NONCE + TAG_BITS / 8 || b[0] != VERSION) return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, b, 1, NONCE))
        cipher.updateAAD(label(direction))
        cipher.doFinal(b, 1 + NONCE, b.size - 1 - NONCE)
    }.getOrNull()

    /** Sealed as [seal] does, left as bytes: what her phone uploads for a picture. For the tests. */
    fun sealBytes(key: ByteArray, direction: String, plain: ByteArray, nonce: ByteArray = ByteArray(NONCE).also(random::nextBytes)): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(label(direction))
        return byteArrayOf(VERSION) + nonce + cipher.doFinal(plain)
    }

    private fun label(direction: String) = "ST1$direction".toByteArray(Charsets.UTF_8)
}

/** A picture of her screen, opened: its note and the JPEG. The plain bytes are the note's length (4 bytes), its JSON, the JPEG. */
class Picture(val note: FrameNote, val jpeg: ByteArray) {
    companion object {
        fun split(plain: ByteArray?): Picture? {
            if (plain == null || plain.size < 4) return null
            val n = ByteBuffer.wrap(plain, 0, 4).int
            if (n < 0 || n > plain.size - 4) return null
            val note = FrameNote.read(plain.decodeToString(4, 4 + n)) ?: return null
            return Picture(note, plain.copyOfRange(4 + n, plain.size))
        }

        /** What her phone seals for one picture. For the tests. */
        fun plain(note: FrameNote, jpeg: ByteArray): ByteArray {
            val meta = note.json().toByteArray(Charsets.UTF_8)
            return ByteBuffer.allocate(4 + meta.size + jpeg.size).putInt(meta.size).put(meta).put(jpeg).array()
        }
    }
}

/** Her phone's code, "ST1:" and 16 + 32 bytes: its two ntfy topics and the key that seals what goes over them. */
class MomCode private constructor(seed: ByteArray, val key: ByteArray, val text: String) {
    private val base = "st" + seed.joinToString("") { "%02x".format(it) }

    /** Her phone's reports and answers. */
    val up: String get() = base + "u"

    /** Josh's asks. */
    val down: String get() = base + "d"

    companion object {
        /** The code in [text], wherever it is in it (a paste may bring words around it), or null. */
        fun parse(text: String?): MomCode? {
            val t = CODE.find(text.orEmpty())?.value ?: return null
            val bytes = runCatching { Base64.getUrlDecoder().decode(t.removePrefix("ST1:")) }.getOrNull() ?: return null
            if (bytes.size != 48) return null
            return MomCode(bytes.copyOfRange(0, 16), bytes.copyOfRange(16, 48), t)
        }

        private val CODE = Regex("""(?<![A-Za-z0-9])ST1:[A-Za-z0-9_-]{64}(?![A-Za-z0-9_-])""")
    }
}
