package app.finlet.store3d

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint

/** Lettering and covers drawn with Canvas. One instance per thread. */
internal class JacketPainter {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val display = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private var scratch: Bitmap? = null

    /** The same bitmap again and again: cleared, or a cover with holes in it shows the last title's through them. */
    private fun canvas(w: Int, h: Int): Bitmap {
        val s = scratch
        if (s != null && s.width == w && s.height == h) return s.also { it.eraseColor(Color.BLACK) }
        s?.recycle()
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
            it.eraseColor(Color.BLACK)
            scratch = it
        }
    }

    fun release() {
        scratch?.recycle()
        scratch = null
    }

    /** A case nobody has sent art for: its colour, its title, a little printing. Fills [out] at [size]. */
    fun placeholder(title: String, color: Int, size: JacketSize, out: IntArray) {
        val w = size.width; val h = size.height
        val bitmap = canvas(w, h)
        val c = Canvas(bitmap)
        val s = size.spine.toFloat()
        val fw = size.front.toFloat()
        paint.shader = LinearGradient(s, 0f, s + fw * 0.4f, h.toFloat(), tone(color, 1.15f), tone(color, 0.62f), Shader.TileMode.CLAMP)
        c.drawRect(s, 0f, w.toFloat(), h.toFloat(), paint)
        paint.shader = null
        paint.color = tone(color, 0.5f)
        c.drawRect(0f, 0f, s, h.toFloat(), paint)
        // A sunburst corner and a title panel: the generic sleeve a shop prints.
        paint.color = withAlpha(0xFFFFFF, 26)
        for (i in 0 until 5) c.drawCircle(s + fw * 0.82f, h * 0.2f, fw * (0.16f + i * 0.11f), paint)
        paint.color = withAlpha(0x120C18, 150)
        c.drawRect(s, h * 0.44f, w.toFloat(), h * 0.86f, paint)
        paint.color = tone(color, 1.7f)
        c.drawRect(s, h * 0.44f, w.toFloat(), h * 0.44f + h * 0.012f, paint)
        c.drawRect(s, h * 0.86f, w.toFloat(), h * 0.86f + h * 0.012f, paint)
        text.typeface = display
        text.color = Color.rgb(250, 240, 222)
        fitText(c, title, s + fw * 0.08f, h * 0.46f, fw * 0.84f, h * 0.38f, fw * 0.17f, true)
        if (size.spine >= 24) spineTitle(c, title, size)
        bitmap.getPixels(out, 0, w, 0, 0, w, h)
    }

    /** A delivered cover, with a spine made from it. Fills [out] at [size]. */
    fun jacket(art: Bitmap, title: String, size: JacketSize, out: IntArray) {
        val w = size.width; val h = size.height
        val bitmap = canvas(w, h)
        val c = Canvas(bitmap)
        if (art.width > art.height * WIDE) wide(c, art, title, size) else stretch(c, art, size)
        bitmap.getPixels(out, 0, w, 0, 0, w, h)
        val spine = edgeColor(out, size)
        if (size.spine >= 24 && title.isNotEmpty()) {
            paint.color = tone(spine, 0.8f)
            c.drawRect(0f, 0f, size.spine.toFloat(), h.toFloat(), paint)
            spineTitle(c, title, size, if (luma(spine) > 130) Color.rgb(30, 22, 34) else Color.rgb(248, 240, 226))
            bitmap.getPixels(out, 0, w, 0, 0, size.spine, h)
        } else {
            for (y in 0 until h) {
                val tone = tone(spine, 0.92f - 0.22f * y / h)
                for (x in 0 until size.spine) out[y * w + x] = tone
            }
        }
    }

    /**
     * Draws [art] over the cover part. The platform's bilinear scaler does the
     * work (a Kotlin averaging loop took 40 ms a cover on an Android 9 TV, this
     * takes 2), after halving whatever is more than twice too big.
     */
    private fun stretch(c: Canvas, art: Bitmap, size: JacketSize) {
        var from = art
        while (from.width >= size.front * 3 && from.height >= size.height * 3) {
            val halved = Bitmap.createScaledBitmap(from, from.width / 2, from.height / 2, true)
            if (from !== art) from.recycle()
            from = halved
        }
        target.set(size.spine.toFloat(), 0f, size.width.toFloat(), size.height.toFloat())
        c.drawBitmap(from, null, target, scaler)
        if (from !== art) from.recycle()
    }

    /**
     * A picture wider than a cover (a home video's still): printed across a
     * sleeve of its own colour with the title under it, the way a shop labels
     * a tape that came with no cover.
     */
    private fun wide(c: Canvas, art: Bitmap, title: String, size: JacketSize) {
        val one = Bitmap.createScaledBitmap(art, 1, 1, true)
        val average = one.getPixel(0, 0) and 0xFFFFFF
        if (one !== art) one.recycle()
        val s = size.spine.toFloat()
        val w = size.width.toFloat(); val h = size.height.toFloat()
        val fw = size.front.toFloat()
        paint.shader = LinearGradient(s, 0f, s, h, tone(average, 0.95f), tone(average, 0.42f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, paint)
        paint.shader = null
        val top = h * 0.13f
        val tall = minOf(fw * art.height / art.width, h * 0.56f)
        paint.color = withAlpha(0xFFFFFF, 210)
        c.drawRect(s, top - h * 0.010f, w, top + tall + h * 0.010f, paint)
        // Filled edge to edge: what a square picture has too much of is cut.
        val keep = (art.width * tall / fw).toInt().coerceIn(1, art.height)
        val from = android.graphics.Rect(0, (art.height - keep) / 2, art.width, (art.height + keep) / 2)
        target.set(s, top, w, top + tall)
        c.drawBitmap(art, from, target, scaler)
        text.typeface = display
        text.color = Color.rgb(250, 242, 226)
        val y = top + tall + h * 0.035f
        fitText(c, title, s + fw * 0.08f, y, fw * 0.84f, h * 0.95f - y, fw * 0.14f, true)
    }

    private val target = RectF()
    private val scaler = Paint(Paint.FILTER_BITMAP_FLAG)

    /** The average of the cover's left tenth: what its printed spine would likely be. */
    private fun edgeColor(p: IntArray, size: JacketSize): Int {
        var r = 0L; var g = 0L; var b = 0L; var n = 0
        val x1 = size.spine + size.front / 10
        var y = 0
        while (y < size.height) {
            for (x in size.spine until x1) {
                val c = p[y * size.width + x]
                r += (c shr 16) and 255; g += (c shr 8) and 255; b += c and 255
                n++
            }
            y += 3
        }
        if (n == 0) return 0xFF222222.toInt()
        return Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
    }

    private fun spineTitle(c: Canvas, title: String, size: JacketSize, color: Int = Color.rgb(248, 240, 226)) {
        text.typeface = display
        text.color = color
        text.textSize = size.spine * 0.58f
        val line = android.text.TextUtils.ellipsize(title, text, size.height * 0.84f, android.text.TextUtils.TruncateAt.END)
        c.save()
        c.rotate(90f)
        c.drawText(line, 0, line.length, size.height * 0.07f, -size.spine * 0.30f, text)
        c.restore()
    }

    /** The default back of a case: a blurb-shaped print with the title. */
    fun back(title: String, color: Int, size: JacketSize, out: IntArray) {
        val w = size.width; val h = size.height
        val bitmap = canvas(w, h)
        val c = Canvas(bitmap)
        val s = size.spine.toFloat(); val fw = size.front.toFloat()
        paint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), tone(color, 0.75f), tone(color, 0.40f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.shader = null
        text.typeface = display
        text.color = Color.rgb(250, 240, 222)
        fitText(c, title, s + fw * 0.09f, h * 0.07f, fw * 0.82f, h * 0.16f, fw * 0.11f, false)
        paint.color = withAlpha(0xFFFFFF, 52)
        val line = h * 0.016f
        for (i in 0 until 9) {
            val len = if (i % 3 == 2) 0.52f else 0.82f - 0.04f * (i % 2)
            val y = h * 0.28f + i * line * 2.1f + (i / 3) * line * 1.6f
            c.drawRoundRect(RectF(s + fw * 0.09f, y, s + fw * (0.09f + len), y + line), line / 2, line / 2, paint)
        }
        paint.color = Color.rgb(240, 234, 222)
        val bx = s + fw * 0.60f; val by = h * 0.84f
        c.drawRect(bx, by, s + fw * 0.91f, h * 0.94f, paint)
        paint.color = Color.rgb(24, 20, 28)
        val random = java.util.Random(title.hashCode().toLong())
        var x = bx + fw * 0.02f
        while (x < s + fw * 0.885f) {
            val bar = fw * (0.004f + 0.008f * random.nextFloat())
            c.drawRect(x, by + h * 0.01f, x + bar, h * 0.93f, paint)
            x += bar + fw * (0.005f + 0.006f * random.nextFloat())
        }
        bitmap.getPixels(out, 0, w, 0, 0, w, h)
    }

    /** Any bitmap stretched over the cover part of [size]. */
    fun cover(art: Bitmap, size: JacketSize, out: IntArray) {
        val bitmap = canvas(size.width, size.height)
        stretch(Canvas(bitmap), art, size)
        bitmap.getPixels(out, 0, size.width, 0, 0, size.width, size.height)
    }

    private fun fitText(c: Canvas, s: String, x: Float, y: Float, w: Float, h: Float, start: Float, center: Boolean) {
        var size = start
        var layout: StaticLayout
        while (true) {
            text.textSize = size
            layout = StaticLayout.Builder.obtain(s, 0, s.length, text, w.toInt().coerceAtLeast(1))
                .setAlignment(if (center) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL)
                .setIncludePad(false).setMaxLines(4).setEllipsize(android.text.TextUtils.TruncateAt.END).build()
            if (layout.height <= h || size < start * 0.5f) break
            size *= 0.88f
        }
        c.save()
        c.translate(x, if (center) y + (h - layout.height) / 2 else y)
        layout.draw(c)
        c.restore()
    }

    companion object {
        fun tone(color: Int, k: Float): Int = Color.rgb(
            (((color shr 16) and 255) * k).toInt().coerceIn(0, 255),
            (((color shr 8) and 255) * k).toInt().coerceIn(0, 255),
            ((color and 255) * k).toInt().coerceIn(0, 255),
        )

        fun withAlpha(color: Int, a: Int): Int = (a shl 24) or (color and 0xFFFFFF)

        fun luma(color: Int): Int =
            (((color shr 16) and 255) * 3 + ((color shr 8) and 255) * 6 + (color and 255)) / 10

        /** Width over height past which art is not a cover. */
        private const val WIDE = 0.9f

        private val SLEEVES = intArrayOf(
            0x7A2E3A, 0x2C5E6E, 0x6B4A86, 0x8A5A2A, 0x2F6B4B, 0x944A2E, 0x3A4A86, 0x7A3A66, 0x4E5A34, 0x2E6E7A,
        )

        /** The box's own colour, or a steady pick from its id. */
        fun sleeve(box: Box): Int =
            if (box.color != 0) box.color and 0xFFFFFF else SLEEVES[Math.floorMod(box.id.hashCode(), SLEEVES.size)]
    }
}

/** Lightbox faces. */
internal object SignPainter {
    const val WIDTH = 512
    const val HEIGHT = 128

    /** The face is authored at [WIDTH] x [HEIGHT] and stretched to the sign, so letters are drawn pre-squeezed. */
    fun draw(sign: Sign): IntArray {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val c = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val top = JacketPainter.tone(StoreBaker.blend(sign.color, 0xFFFFFF, 0.16f), 1.0f)
        val bottom = JacketPainter.tone(sign.color, 0.66f)
        paint.shader = LinearGradient(0f, 0f, 0f, HEIGHT.toFloat(), top, bottom, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), paint)
        // Tubes behind the acrylic: brighter across the middle.
        paint.shader = LinearGradient(
            0f, 0f, 0f, HEIGHT.toFloat(),
            intArrayOf(0x00FFFFFF, 0x38FFFFFF, 0x00FFFFFF), floatArrayOf(0.1f, 0.5f, 0.9f), Shader.TileMode.CLAMP,
        )
        c.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f
        paint.color = Color.argb(150, 255, 248, 232)
        c.drawRoundRect(RectF(9f, 9f, WIDTH - 9f, HEIGHT - 9f), 12f, 12f, paint)

        val aspect = sign.width / sign.height
        val squeeze = (WIDTH.toFloat() / HEIGHT) / aspect
        val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
        text.typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
        text.textAlign = Paint.Align.CENTER
        text.letterSpacing = 0.05f
        text.textSize = 66f
        text.textScaleX = squeeze
        val label = sign.text.uppercase()
        while (text.measureText(label) > WIDTH - 60f && text.textSize > 20f) text.textSize -= 2f
        val base = HEIGHT / 2f - (text.ascent() + text.descent()) / 2f
        text.color = Color.argb(110, 20, 8, 20)
        c.drawText(label, WIDTH / 2f, base + 3.5f, text)
        text.color = Color.rgb(255, 250, 238)
        c.drawText(label, WIDTH / 2f, base, text)
        val out = IntArray(WIDTH * HEIGHT)
        bitmap.getPixels(out, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
        bitmap.recycle()
        return out
    }
}
