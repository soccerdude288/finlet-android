package app.finlet.android.ui.store

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils

/**
 * Prints the back of a held case: a still, the tagline, the synopsis, and the
 * rating, year, runtime and genres along the foot. Any thread.
 */
internal object StoreBackCover {
    const val WIDTH = 512
    const val HEIGHT = 768
    private const val MARGIN = 34f
    private const val STILL_HEIGHT = 232
    private const val FOOT = 92f

    fun paint(facts: StoreFacts, front: Bitmap?, still: Bitmap?): Bitmap {
        val out = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val w = WIDTH.toFloat()
        val h = HEIGHT.toFloat()
        val ink = ink(front ?: still)
        paint.shader = LinearGradient(0f, 0f, 0f, h, tone(ink, 0.50f, 0.10f), tone(ink, 0.24f, 0.05f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, paint)
        paint.shader = null

        var y = MARGIN
        if (still != null) {
            c.drawBitmap(still, cropped(still), RectF(0f, 0f, w, STILL_HEIGHT.toFloat()), paint)
            // The picture melts into the print.
            paint.shader = LinearGradient(
                0f, STILL_HEIGHT * 0.55f, 0f, STILL_HEIGHT.toFloat() + 1,
                Color.TRANSPARENT, tone(ink, 0.42f, 0.085f), Shader.TileMode.CLAMP,
            )
            c.drawRect(0f, 0f, w, STILL_HEIGHT.toFloat() + 1, paint)
            paint.shader = null
            y = STILL_HEIGHT + 14f
        }
        val foot = h - FOOT - MARGIN * 0.6f
        y += text(c, facts.title, y, 40f, display, CREAM, maxLines = 2)
        facts.tagline?.let { y += 8f + text(c, it, y + 4f, 26f, italic, GOLD, maxLines = 2) }
        facts.synopsis?.let { synopsis ->
            y += 14f
            var size = 28f
            // As large as fits; past the smallest it is cut at a line.
            while (size > 23f && layout(synopsis, size, body, CREAM, Int.MAX_VALUE).height > foot - y) size -= 1f
            val line = layout("x", size, body, CREAM, 1).height
            val lines = ((foot - y) / line).toInt()
            if (lines > 0) text(c, synopsis, y, size, body, CREAM, lines)
        }

        paint.color = Color.argb(70, 255, 246, 228)
        c.drawRect(MARGIN, foot + 12f, w - MARGIN, foot + 13.5f, paint)
        var x = MARGIN
        val mid = foot + 12f + FOOT * 0.36f
        facts.rating?.let { x += badge(c, it, x, mid, paint) + 16f }
        val label = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = body
            color = CREAM
            textSize = 25f
        }
        val baseline = mid - (label.ascent() + label.descent()) / 2
        c.drawText(fit(facts.line, label, w - MARGIN - x), x, baseline, label)
        label.textSize = 22f
        label.color = Color.argb(200, 250, 240, 222)
        c.drawText(fit(facts.genres, label, w - 2 * MARGIN), MARGIN, foot + 12f + FOOT * 0.90f, label)
        return out
    }

    private fun fit(text: String, paint: TextPaint, width: Float): String =
        TextUtils.ellipsize(text, paint, width, TextUtils.TruncateAt.END).toString()

    private fun badge(c: Canvas, rating: String, x: Float, mid: Float, paint: Paint): Float {
        val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = display
            color = CREAM
            textSize = 26f
        }
        val width = text.measureText(rating) + 24f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.5f
        paint.color = CREAM
        c.drawRoundRect(RectF(x, mid - 20f, x + width, mid + 20f), 5f, 5f, paint)
        paint.style = Paint.Style.FILL
        c.drawText(rating, x + 12f, mid - (text.ascent() + text.descent()) / 2, text)
        return width
    }

    private fun layout(s: String, size: Float, face: Typeface, color: Int, maxLines: Int): StaticLayout {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = face
            this.color = color
            textSize = size
        }
        return StaticLayout.Builder.obtain(s, 0, s.length, paint, (WIDTH - 2 * MARGIN).toInt())
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setLineSpacing(0f, 1.12f)
            .setMaxLines(maxLines)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()
    }

    private fun text(c: Canvas, s: String, y: Float, size: Float, face: Typeface, color: Int, maxLines: Int): Float {
        val layout = layout(s, size, face, color, maxLines)
        c.save()
        c.translate(MARGIN, y)
        layout.draw(c)
        c.restore()
        return layout.height.toFloat()
    }

    private fun cropped(b: Bitmap): Rect {
        val want = WIDTH.toFloat() / STILL_HEIGHT
        val have = b.width.toFloat() / b.height
        return if (have > want) {
            val cut = ((b.width - b.height * want) / 2).toInt()
            Rect(cut, 0, b.width - cut, b.height)
        } else {
            // Faces are in the upper half of a still.
            val keep = (b.width / want).toInt()
            val top = ((b.height - keep) * 0.3f).toInt()
            Rect(0, top, b.width, top + keep)
        }
    }

    /** The art's own colour, as an RGB int. */
    private fun ink(art: Bitmap?): Int {
        if (art == null) return 0x4A3450
        val one = Bitmap.createScaledBitmap(art, 1, 1, true)
        return one.getPixel(0, 0) and 0xFFFFFF
    }

    /** [color] at a given brightness, whatever its own: print must stay readable on it. */
    private fun tone(color: Int, value: Float, floor: Float): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color or 0xFF000000.toInt(), hsv)
        hsv[1] = minOf(hsv[1], 0.55f)
        hsv[2] = floor + (value - floor) * 0.62f
        return Color.HSVToColor(hsv)
    }

    private val display = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private val body = Typeface.create("sans-serif", Typeface.NORMAL)
    private val italic = Typeface.create("sans-serif-medium", Typeface.ITALIC)
    private val CREAM = Color.rgb(250, 242, 226)
    private val GOLD = Color.rgb(255, 205, 128)
}
