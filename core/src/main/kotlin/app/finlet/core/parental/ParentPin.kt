package app.finlet.core.parental

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Parent-PIN hashing and blob (de)coding — the pure half of the iOS
 * `AppStore` parent-PIN logic (MovieTime/App/AppStore.swift, "Parent PIN"
 * section). The store layer owns WHERE the blob lives (per server, surviving
 * sign-out) and wires verification into the shared gate lockout; this class
 * owns the format and the compare.
 *
 * Blob format matches Swift's `JSONEncoder` output for
 * `StoredPIN { salt: Data, hash: Data }` — a JSON object with base64-encoded
 * `salt` (16 random bytes) and `hash` (SHA-256 of salt + PIN's UTF-8 bytes).
 * Early builds stored the raw digits; the first verify of such a plaintext
 * blob migrates it in place (see [VerifyResult.migratedBlob]).
 */
class ParentPin(
    private val random: SecureRandom = SecureRandom(),
    private val json: Json = Json { ignoreUnknownKeys = true },
) {

    @Serializable
    private data class StoredPin(val salt: String, val hash: String)

    /** Exactly four digits, like the iOS PIN pad enforces. */
    fun isWellFormed(pin: String): Boolean =
        pin.length == PIN_LENGTH && pin.all { it in '0'..'9' }

    /**
     * Salted-hash envelope for a new (or replacement) PIN, or null when the
     * value isn't exactly four digits — a malformed value must never replace
     * an existing PIN.
     */
    fun encode(pin: String): ByteArray? {
        if (!isWellFormed(pin)) return null
        val salt = ByteArray(SALT_LENGTH).also(random::nextBytes)
        val stored = StoredPin(
            salt = Base64.getEncoder().encodeToString(salt),
            hash = Base64.getEncoder().encodeToString(hashPin(pin, salt)),
        )
        return json.encodeToString(StoredPin.serializer(), stored).encodeToByteArray()
    }

    enum class Check {
        /** Correct PIN — the caller resets the shared gate lockout. */
        MATCH,

        /** Wrong PIN — the caller registers a gate-lockout strike. */
        MISMATCH,

        /** Unreadable blob: neither a match NOR a strike. */
        UNREADABLE,
    }

    class VerifyResult(
        val check: Check,
        /**
         * When the stored blob was a legacy plaintext PIN, the freshly hashed
         * replacement the caller must re-store (migration happens on ANY
         * verify of a plaintext blob, matching or not — same as iOS).
         */
        val migratedBlob: ByteArray? = null,
    )

    /**
     * Checks a PIN guess against a stored blob. The caller gates on the
     * lockout FIRST (locked out -> no verify at all), then maps the result:
     * MATCH resets failures, MISMATCH registers one, UNREADABLE does neither.
     */
    fun verify(guess: String, blob: ByteArray): VerifyResult {
        val hashed = decodeStored(blob)
        if (hashed != null) {
            val (salt, hash) = hashed
            val matches = MessageDigest.isEqual(hashPin(guess, salt), hash)
            return VerifyResult(if (matches) Check.MATCH else Check.MISMATCH)
        }
        // Migration path: the early plaintext blob (strict UTF-8, four
        // digits) is re-stored hashed the first time it's seen.
        val plain = runCatching { blob.decodeToString(throwOnInvalidSequence = true) }.getOrNull()
        if (plain != null && isWellFormed(plain)) {
            return VerifyResult(
                check = if (guess == plain) Check.MATCH else Check.MISMATCH,
                migratedBlob = encode(plain),
            )
        }
        return VerifyResult(Check.UNREADABLE)
    }

    /** JSON + base64 decode; null when the blob isn't a salted-hash envelope. */
    private fun decodeStored(blob: ByteArray): Pair<ByteArray, ByteArray>? = runCatching {
        val stored = json.decodeFromString(
            StoredPin.serializer(),
            blob.decodeToString(throwOnInvalidSequence = true),
        )
        Base64.getDecoder().decode(stored.salt) to Base64.getDecoder().decode(stored.hash)
    }.getOrNull()

    companion object {
        const val PIN_LENGTH = 4
        private const val SALT_LENGTH = 16

        fun hashPin(pin: String, salt: ByteArray): ByteArray =
            MessageDigest.getInstance("SHA-256").digest(salt + pin.encodeToByteArray())
    }
}
