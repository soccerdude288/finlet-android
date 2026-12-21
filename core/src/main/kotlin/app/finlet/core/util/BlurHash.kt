package app.finlet.core.util

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.withSign

// BlurHash decoder (port of MovieTime/Core/BlurHash.swift).
// Pure-Kotlin decoder for Jellyfin's `ImageBlurHashes` (the standard
// blurhash format, https://blurha.sh). Cards decode the item's hash into a
// tiny pixel grid and show the real artwork's blur instantly while the JPEG
// loads. No Android dependencies — the app layer wraps the ARGB pixels in a
// Bitmap (and owns any decode cache).
object BlurHash {

    /** A decoded blurhash: `width * height` ARGB pixels, row-major, opaque alpha. */
    class Pixels(val width: Int, val height: Int, val pixels: IntArray)

    private const val ALPHABET =
        "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz#\$%*+,-.:;=?@[]^_{|}~"

    private val charValues: Map<Char, Int> =
        ALPHABET.withIndex().associate { (index, char) -> char to index }

    /** Base-83 decode of a substring; null on any foreign character. */
    internal fun decode83(string: CharSequence): Int? {
        var value = 0
        for (char in string) {
            val digit = charValues[char] ?: return null
            value = value * 83 + digit
        }
        return value
    }

    private fun srgbToLinear(value: Int): Float {
        val v = value / 255f
        return if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)
    }

    private fun linearToSrgb(value: Float): Int {
        val v = value.coerceIn(0f, 1f)
        val scaled = if (v <= 0.0031308f) {
            v * 12.92f * 255 + 0.5f
        } else {
            (1.055f * v.pow(1 / 2.4f) - 0.055f) * 255 + 0.5f
        }
        return scaled.toInt().coerceIn(0, 255)
    }

    private fun signPow(value: Float, exp: Float): Float =
        abs(value).pow(exp).withSign(value)

    /**
     * Decode [hash] into a small ARGB pixel grid (pixel dimensions [width] x
     * [height] — keep them tiny, ~32px; the renderer scales it up blurred by
     * nature). Returns null for malformed hashes.
     */
    fun decode(hash: String, width: Int, height: Int, punch: Float = 1f): Pixels? {
        if (width <= 0 || height <= 0 || hash.length < 6) return null
        val sizeFlag = decode83(hash.subSequence(0, 1)) ?: return null
        val componentsX = (sizeFlag % 9) + 1
        val componentsY = (sizeFlag / 9) + 1
        if (hash.length != 4 + 2 * componentsX * componentsY) return null

        val quantisedMax = decode83(hash.subSequence(1, 2)) ?: return null
        val maxValue = (quantisedMax + 1) / 166f

        val componentCount = componentsX * componentsY
        val colors = FloatArray(componentCount * 3)
        for (i in 0 until componentCount) {
            if (i == 0) {
                val value = decode83(hash.subSequence(2, 6)) ?: return null
                colors[0] = srgbToLinear(value shr 16)
                colors[1] = srgbToLinear((value shr 8) and 255)
                colors[2] = srgbToLinear(value and 255)
            } else {
                val start = 4 + i * 2
                val value = decode83(hash.subSequence(start, start + 2)) ?: return null
                colors[i * 3] = signPow(((value / (19 * 19)).toFloat() - 9) / 9, 2f) * maxValue * punch
                colors[i * 3 + 1] = signPow(((value / 19 % 19).toFloat() - 9) / 9, 2f) * maxValue * punch
                colors[i * 3 + 2] = signPow(((value % 19).toFloat() - 9) / 9, 2f) * maxValue * punch
            }
        }

        // The DCT basis is separable — cos(pi*x*i/w)*cos(pi*y*j/h) — so
        // precompute two flat cosine tables instead of calling cos() per pixel
        // per component (~cX*w + cY*h ~ 200 calls vs ~w*h*cX*cY ~ 25k for a
        // 32x32 decode of a 5x4 hash).
        val cosX = FloatArray(componentsX * width)
        for (i in 0 until componentsX) {
            for (x in 0 until width) {
                cosX[i * width + x] = cos(Math.PI * x * i / width).toFloat()
            }
        }
        val cosY = FloatArray(componentsY * height)
        for (j in 0 until componentsY) {
            for (y in 0 until height) {
                cosY[j * height + y] = cos(Math.PI * y * j / height).toFloat()
            }
        }

        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                var r = 0f
                var g = 0f
                var b = 0f
                for (j in 0 until componentsY) {
                    val cy = cosY[j * height + y]
                    for (i in 0 until componentsX) {
                        val basis = cosX[i * width + x] * cy
                        val colorIndex = (i + j * componentsX) * 3
                        r += colors[colorIndex] * basis
                        g += colors[colorIndex + 1] * basis
                        b += colors[colorIndex + 2] * basis
                    }
                }
                pixels[y * width + x] = (0xFF shl 24) or
                    (linearToSrgb(r) shl 16) or
                    (linearToSrgb(g) shl 8) or
                    linearToSrgb(b)
            }
        }
        return Pixels(width, height, pixels)
    }
}
