package com.macedonga.visor.bridge

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-256-GCM, as Josh's page does it with WebCrypto: a version byte, a 12-byte nonce, then the sealed bytes, in
 * unpadded base64url. The direction is sealed in too, so a report cannot be played back to her phone as an ask.
 */
object Seal {
    const val UP = "u"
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

    /** [plain] sealed as [seal] seals text, but left as bytes: a picture of her screen goes up as a file. */
    fun sealBytes(key: ByteArray, direction: String, plain: ByteArray, nonce: ByteArray = ByteArray(NONCE).also(random::nextBytes)): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(label(direction))
        return byteArrayOf(VERSION) + nonce + cipher.doFinal(plain)
    }

    /** What the page does with a file from [sealBytes]: the bytes, or null. */
    fun openBytes(key: ByteArray, direction: String, b: ByteArray): ByteArray? = runCatching {
        if (b.size < 1 + NONCE + TAG_BITS / 8 || b[0] != VERSION) return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, b, 1, NONCE))
        cipher.updateAAD(label(direction))
        cipher.doFinal(b, 1 + NONCE, b.size - 1 - NONCE)
    }.getOrNull()

    /** The plain text, or null for anything not sealed with [key] for [direction]. */
    fun open(key: ByteArray, direction: String, text: String): String? = runCatching {
        val b = Base64.getUrlDecoder().decode(text.trim())
        if (b.size < 1 + NONCE + TAG_BITS / 8 || b[0] != VERSION) return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, b, 1, NONCE))
        cipher.updateAAD(label(direction))
        String(cipher.doFinal(b, 1 + NONCE, b.size - 1 - NONCE), Charsets.UTF_8)
    }.getOrNull()

    private fun label(direction: String) = "ST1$direction".toByteArray(Charsets.UTF_8)
}
