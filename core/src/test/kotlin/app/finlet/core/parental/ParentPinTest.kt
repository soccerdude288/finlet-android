package app.finlet.core.parental

import java.security.SecureRandom
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ports the pure-logic halves of the iOS parent-PIN tests
 * (MovieTimeTests/AppStoreTests.swift, "Parent PIN" section).
 */
class ParentPinTest {

    private val pin = ParentPin(SecureRandom(byteArrayOf(1, 2, 3)))

    @Test
    fun encodeThenVerifyRoundTrips() {
        val blob = pin.encode("1234")
        assertNotNull(blob)
        assertEquals(ParentPin.Check.MATCH, pin.verify("1234", blob!!).check)
        assertEquals(ParentPin.Check.MISMATCH, pin.verify("9999", blob).check)
        assertEquals(ParentPin.Check.MISMATCH, pin.verify("", blob).check)
    }

    @Test
    fun rejectsMalformedValues() {
        // Mirrors testParentPINRejectsMalformedValues /
        // testMalformedPINValueCannotReplaceExistingPIN: encode returns null,
        // so the caller keeps any existing blob.
        assertNull(pin.encode("12"))      // too short
        assertNull(pin.encode("abcd"))    // not digits
        assertNull(pin.encode("12345"))   // too long
        assertNotNull(pin.encode("0042")) // leading zero is fine
    }

    @Test
    fun blobMatchesSwiftJSONEncoderShape() {
        // Swift's JSONEncoder writes Data fields as base64 strings:
        // {"salt":"<b64 16 bytes>","hash":"<b64 32 bytes>"}.
        val blob = pin.encode("1234")!!
        val obj = Json.parseToJsonElement(blob.decodeToString()).jsonObject
        assertEquals(setOf("salt", "hash"), obj.keys)
        val salt = java.util.Base64.getDecoder().decode(obj["salt"]!!.jsonPrimitive.content)
        val hash = java.util.Base64.getDecoder().decode(obj["hash"]!!.jsonPrimitive.content)
        assertEquals(16, salt.size)
        assertEquals(32, hash.size)
        assertTrue(ParentPin.hashPin("1234", salt).contentEquals(hash))
    }

    @Test
    fun saltsDifferAcrossEncodes() {
        val a = pin.encode("1234")!!.decodeToString()
        val b = pin.encode("1234")!!.decodeToString()
        assertNotEquals("re-encoding must draw a fresh salt", a, b)
    }

    @Test
    fun plaintextBlobMigratesToHashOnVerify() {
        // Port of testPlaintextPINBlobMigratesToHashOnVerify: early builds
        // stored the raw digits; the first verify re-stores the salted hash
        // without changing behavior.
        val legacy = "1234".encodeToByteArray()

        val wrong = pin.verify("9999", legacy)
        assertEquals(ParentPin.Check.MISMATCH, wrong.check)
        assertNotNull("migration happens even on a wrong guess", wrong.migratedBlob)

        val right = pin.verify("1234", legacy)
        assertEquals(ParentPin.Check.MATCH, right.check)
        val migrated = right.migratedBlob
        assertNotNull(migrated)
        assertFalse("blob must no longer be plaintext", migrated!!.contentEquals(legacy))

        // The hashed blob still verifies, and no further migration happens.
        val again = pin.verify("1234", migrated)
        assertEquals(ParentPin.Check.MATCH, again.check)
        assertNull(again.migratedBlob)
    }

    @Test
    fun unreadableBlobIsNeitherMatchNorStrike() {
        // Not JSON, not strict UTF-8, not four digits -> UNREADABLE, which
        // the caller maps to "no match, no lockout strike".
        val garbage = byteArrayOf(-1, -2, 0x42, -128)
        assertEquals(ParentPin.Check.UNREADABLE, pin.verify("1234", garbage).check)

        // Valid UTF-8 but not a PIN and not the envelope.
        assertEquals(
            ParentPin.Check.UNREADABLE,
            pin.verify("1234", "not-a-pin".encodeToByteArray()).check,
        )

        // JSON envelope with invalid base64 fields is unreadable too (the
        // Swift Data decode would fail the same way).
        val badB64 = """{"salt":"!!!","hash":"???"}""".encodeToByteArray()
        assertEquals(ParentPin.Check.UNREADABLE, pin.verify("1234", badB64).check)
    }

    @Test
    fun pinLengthMatchesIOS() {
        assertEquals(4, ParentPin.PIN_LENGTH)
        assertTrue(pin.isWellFormed("0000"))
        assertFalse(pin.isWellFormed("00 0"))
        assertFalse(pin.isWellFormed("١٢٣٤")) // non-ASCII digits are rejected
    }
}
