package app.finlet.core.store

/**
 * 64-bit hashing that agrees across launches and devices: FNV-1a, with the
 * constants of the Swift `StableHash`, so the same library and seed give the
 * same store on Apple TV and here.
 */
object StableHash {
    private const val OFFSET_BASIS: ULong = 0xcbf29ce484222325uL
    private const val PRIME: ULong = 0x00000100000001b3uL

    /** FNV-1a 64 over the string's UTF-8 bytes. */
    fun hash(string: String): ULong {
        var hash = OFFSET_BASIS
        for (byte in string.encodeToByteArray()) {
            hash = (hash xor (byte.toInt() and 0xff).toULong()) * PRIME
        }
        return hash
    }

    /**
     * Order-sensitive fold of pre-hashed values: each value's 8 little-endian
     * bytes through the same stream. Empty input returns the offset basis.
     */
    fun combine(values: Iterable<ULong>): ULong {
        var hash = OFFSET_BASIS
        for (value in values) {
            var v = value
            repeat(8) {
                hash = (hash xor (v and 0xffuL)) * PRIME
                v = v shr 8
            }
        }
        return hash
    }
}

/**
 * SplitMix64 (Steele/Lea, Vigna's reference): the only permitted source of
 * randomness for store cosmetics, so a (catalog, seed) pair always gives the
 * same store.
 */
class SplitMix64(seed: ULong) {
    private var state: ULong = seed

    fun next(): ULong {
        state += 0x9e3779b97f4a7c15uL
        var z = state
        z = (z xor (z shr 30)) * 0xbf58476d1ce4e5b9uL
        z = (z xor (z shr 27)) * 0x94d049bb133111ebuL
        return z xor (z shr 31)
    }
}
