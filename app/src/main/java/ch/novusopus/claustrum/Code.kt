package ch.novusopus.claustrum

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * The unlock code: 32 symbols the owner writes on paper. Only its salted
 * PBKDF2 hash is ever stored ([CodeHash]); the plaintext lives in memory just
 * long enough to show it once and to check what was typed.
 */
object Code {
    // 24 letters without I and O, 8 digits without 0 and 1: exactly 32 symbols,
    // so each one is 5 random bits (160 bits in total). Only upper case is ever
    // shown, which also keeps "l" out.
    const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    const val LENGTH = 32
    private const val GROUP = 4

    fun generate(random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(LENGTH).also(random::nextBytes)
        return String(CharArray(LENGTH) { ALPHABET[bytes[it].toInt() and 31] })
    }

    /** Case-insensitive, and spaces and dashes don't count: "abcd-efgh …" == "ABCDEFGH…". */
    fun normalize(input: CharSequence): String = buildString {
        for (c in input) if (!c.isWhitespace() && c !in DASHES) append(c.uppercaseChar())
    }

    fun isWellFormed(normalized: String) =
        normalized.length == LENGTH && normalized.all { it in ALPHABET }

    /** "ABCD EFGH …" — blocks of four, as shown on screen and written on paper. */
    fun grouped(code: String) = code.chunked(GROUP).joinToString(" ")

    // Keyboards like to "correct" a typed hyphen into one of the others.
    private const val DASHES = "-‐‑‒–—"
}

/** Salted PBKDF2-HMAC-SHA256 of a normalized code. */
class CodeHash(val salt: ByteArray, val iterations: Int, val hash: ByteArray) {

    /** Slow on purpose (about a second): call it off the main thread. */
    fun matches(normalized: String): Boolean =
        MessageDigest.isEqual(derive(normalized, salt, iterations), hash)

    companion object {
        const val ITERATIONS = 600_000
        private const val SALT_BYTES = 16
        private const val HASH_BITS = 256

        fun create(normalized: String, random: SecureRandom = SecureRandom()): CodeHash {
            val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
            return CodeHash(salt, ITERATIONS, derive(normalized, salt, ITERATIONS))
        }

        fun derive(password: String, salt: ByteArray, iterations: Int): ByteArray {
            val spec = PBEKeySpec(password.toCharArray(), salt, iterations, HASH_BITS)
            try {
                return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
        }
    }
}
