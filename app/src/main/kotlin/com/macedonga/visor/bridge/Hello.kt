package com.macedonga.visor.bridge

import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * How her phone hands its [BridgeCode] to Josh's page with nothing to do on her side. The build carries the page's
 * public key (P-256, SubjectPublicKeyInfo); the phone agrees a key with it from a throwaway key of its own, seals the
 * code with that, and posts both to a topic named from the page's key. Only the page, holding the private half, can
 * open it. Anyone can read the app's copy of the public key: it only lets them seal messages for the page.
 */
object Hello {
    const val PREFIX = "STK1:"
    const val DIRECTION = "h"
    private val salt = "ST1 hello salt".toByteArray(Charsets.UTF_8)
    private val info = "ST1 hello".toByteArray(Charsets.UTF_8)

    /** The page's key as the build carries it, "STK1:" and the key in base64url; null if missing or not a P-256 key. */
    fun joshKey(text: String?): ByteArray? {
        val t = text?.trim().orEmpty()
        if (!t.startsWith(PREFIX)) return null
        val spki = runCatching { Base64.getUrlDecoder().decode(t.removePrefix(PREFIX)) }.getOrNull() ?: return null
        return spki.takeIf { runCatching { publicKey(it) }.isSuccess }
    }

    /**
     * Every page key in [text], one per line (or comma): Josh's page in each browser he uses has a key of its own, and
     * her phone says hello to each. Keys that don't read are left out, and so are repeats.
     */
    fun joshKeys(text: String?): List<ByteArray> =
        text.orEmpty().split(',', '\n').mapNotNull { joshKey(it) }.distinctBy { it.toList() }

    /** Where hellos for the page with [joshKey] go. */
    fun topic(joshKey: ByteArray): String =
        "st" + MessageDigest.getInstance("SHA-256").digest(joshKey).take(16).joinToString("") { "%02x".format(it) } + "h"

    /** "H1.", the throwaway public key, ".", then [plain] sealed for the page. */
    fun make(joshKey: ByteArray, plain: String): String {
        val gen = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        val mine = gen.generateKeyPair()
        return makeWith(joshKey, plain, mine.private, mine.public.encoded, null)
    }

    internal fun makeWith(joshKey: ByteArray, plain: String, mine: PrivateKey, mineSpki: ByteArray, nonce: ByteArray?): String {
        val key = derive(mine, joshKey)
        val sealed = if (nonce == null) Seal.seal(key, DIRECTION, plain) else Seal.seal(key, DIRECTION, plain, nonce)
        return "H1." + Base64.getUrlEncoder().withoutPadding().encodeToString(mineSpki) + "." + sealed
    }

    /** What the page does, kept here so the tests can check both halves. */
    fun open(josh: PrivateKey, text: String): String? = runCatching {
        val parts = text.trim().split('.')
        if (parts.size != 3 || parts[0] != "H1") return null
        val theirs = Base64.getUrlDecoder().decode(parts[1])
        Seal.open(derive(josh, theirs), DIRECTION, parts[2])
    }.getOrNull()

    private fun derive(mine: PrivateKey, theirs: ByteArray): ByteArray {
        val agree = KeyAgreement.getInstance("ECDH")
        agree.init(mine)
        agree.doPhase(publicKey(theirs), true)
        return hkdf(agree.generateSecret())
    }

    private fun publicKey(spki: ByteArray) = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki))

    /** HKDF-SHA256 for one 32-byte key, as WebCrypto's HKDF gives it. */
    private fun hkdf(secret: ByteArray): ByteArray {
        val extract = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(salt, "HmacSHA256")) }.doFinal(secret)
        return Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(extract, "HmacSHA256")) }.doFinal(info + byteArrayOf(1))
    }
}
