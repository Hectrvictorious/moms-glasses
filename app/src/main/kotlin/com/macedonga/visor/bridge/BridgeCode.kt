package com.macedonga.visor.bridge

import java.security.SecureRandom
import java.util.Base64

/**
 * What her phone and Josh's page share: two ntfy topics, named from [seed], and the [key] that seals what goes over them.
 * Her phone makes it and shows it as a QR code; Josh's page reads it once.
 */
class BridgeCode(val seed: ByteArray, val key: ByteArray) {
    init {
        require(seed.size == SEED_BYTES && key.size == KEY_BYTES) { "a bridge code is $SEED_BYTES + $KEY_BYTES bytes" }
    }

    private val base = "st" + seed.joinToString("") { "%02x".format(it) }

    /** Her phone's reports, read by Josh's page. */
    val up: String get() = base + "u"

    /** Josh's asks, read by her phone. */
    val down: String get() = base + "d"

    fun text(): String = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(seed + key)

    companion object {
        const val PREFIX = "ST1:"
        const val SEED_BYTES = 16
        const val KEY_BYTES = 32

        fun fresh(random: SecureRandom = SecureRandom()) =
            BridgeCode(ByteArray(SEED_BYTES).also(random::nextBytes), ByteArray(KEY_BYTES).also(random::nextBytes))

        fun parse(text: String?): BridgeCode? {
            val t = text?.trim() ?: return null
            if (!t.startsWith(PREFIX)) return null
            val bytes = runCatching { Base64.getUrlDecoder().decode(t.removePrefix(PREFIX)) }.getOrNull() ?: return null
            if (bytes.size != SEED_BYTES + KEY_BYTES) return null
            return BridgeCode(bytes.copyOfRange(0, SEED_BYTES), bytes.copyOfRange(SEED_BYTES, bytes.size))
        }
    }
}
