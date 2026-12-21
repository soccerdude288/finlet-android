package app.finlet.core.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BlurHashTest {

    // Canonical blurha.sh sample: 4x3 components, warm landscape.
    private val knownHash = "LEHV6nWB2yk8pyo0adR*.7kCMdnj"

    @Test
    fun `decodes known hash with correct dimensions and pixel count`() {
        val result = BlurHash.decode(knownHash, width = 8, height = 8)
        assertNotNull(result)
        result!!
        assertEquals(8, result.width)
        assertEquals(8, result.height)
        assertEquals(64, result.pixels.size)
    }

    @Test
    fun `decoded pixels are opaque and plausible`() {
        val result = BlurHash.decode(knownHash, width = 8, height = 8)!!
        for (pixel in result.pixels) {
            assertEquals("alpha must be opaque", 0xFF, (pixel ushr 24) and 0xFF)
        }
        // The image is not black: some pixel carries a non-zero RGB payload.
        assertTrue(result.pixels.any { it and 0x00FFFFFF != 0 })
        // The image is not flat: at least two distinct colors appear.
        assertTrue(result.pixels.distinct().size > 1)
    }

    @Test
    fun `decode respects requested non-square dimensions`() {
        val result = BlurHash.decode(knownHash, width = 6, height = 4)
        assertNotNull(result)
        assertEquals(6, result!!.width)
        assertEquals(4, result.height)
        assertEquals(24, result.pixels.size)
    }

    @Test
    fun `empty and too-short hashes return null`() {
        assertNull(BlurHash.decode("", width = 8, height = 8))
        assertNull(BlurHash.decode("LEHV6", width = 8, height = 8))
    }

    @Test
    fun `hash with wrong length for its size flag returns null`() {
        // Truncated and padded variants of a valid hash.
        assertNull(BlurHash.decode(knownHash.dropLast(1), width = 8, height = 8))
        assertNull(BlurHash.decode(knownHash + "0", width = 8, height = 8))
    }

    @Test
    fun `hash with characters outside the base-83 alphabet returns null`() {
        // Same length as the valid hash, but ' ' and '!' are not base-83 digits.
        assertNull(BlurHash.decode("LEHV6nWB2yk8pyo0adR*.7kCMdn ", width = 8, height = 8))
        assertNull(BlurHash.decode("!EHV6nWB2yk8pyo0adR*.7kCMdnj", width = 8, height = 8))
    }

    @Test
    fun `non-positive dimensions return null`() {
        assertNull(BlurHash.decode(knownHash, width = 0, height = 8))
        assertNull(BlurHash.decode(knownHash, width = 8, height = 0))
        assertNull(BlurHash.decode(knownHash, width = -1, height = 8))
    }

    @Test
    fun `decode83 rejects foreign characters and accepts alphabet`() {
        assertEquals(21, BlurHash.decode83("L"))
        assertNull(BlurHash.decode83("L "))
    }
}
