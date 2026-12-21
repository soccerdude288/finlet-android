package app.finlet.storelab

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.util.Random

/** Invented titles and drawn covers, so nothing here belongs to anyone. */
object LabArt {
    private val first = listOf(
        "The Last", "Midnight", "Copper", "Beyond the", "Silent", "Return to", "Paper", "The Crimson", "Under the", "Seven",
        "A Quiet", "Electric", "The Lost", "Winter", "Summer of the", "Hollow", "Neon", "The Secret", "Broken", "Golden",
    )
    private val second = listOf(
        "Lighthouse", "Harbor", "Comet", "Orchard", "Detective", "Robots", "Tide", "Kingdom", "Carousel", "Mountain",
        "Signal", "Dinosaur", "Masquerade", "Highway", "Garden", "Pirates", "Moon", "Circus", "Express", "Wolves",
        "Submarine", "Cathedral", "Tigers",
    )

    fun title(i: Int): String = "${first[i * 7 % first.size]} ${second[(i * 11 + i / 20) % second.size]}" + if (i % 37 == 5) " II" else ""

    fun cover(i: Int, title: String, width: Int): Bitmap {
        val w = width
        val h = width * 3 / 2
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val r = Random(i * 7919L + 13)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val hue = r.nextFloat() * 360f
        fun hsv(hh: Float, s: Float, v: Float) = Color.HSVToColor(floatArrayOf((hh + 360f) % 360f, s, v))
        val light = r.nextInt(4) == 0
        val top = hsv(hue, if (light) 0.25f else 0.7f, if (light) 0.95f else 0.45f)
        val bottom = hsv(hue + 40 + r.nextInt(60), 0.75f, if (light) 0.8f else 0.75f)
        paint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), top, bottom, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.shader = null
        val accent = hsv(hue + 180 + r.nextInt(40), 0.8f, 0.95f)
        val dark = hsv(hue, 0.6f, 0.14f)
        when (r.nextInt(6)) {
            0 -> { // Sun and hills
                paint.color = accent
                c.drawCircle(w * 0.5f, h * 0.42f, w * 0.28f, paint)
                for (k in 0..2) {
                    paint.color = hsv(hue + k * 12, 0.6f, 0.34f - k * 0.1f)
                    val p = Path()
                    p.moveTo(0f, h * (0.55f + k * 0.12f))
                    for (x in 0..8) p.lineTo(w * x / 8f, h * (0.5f + k * 0.13f + 0.09f * r.nextFloat()))
                    p.lineTo(w.toFloat(), h.toFloat()); p.lineTo(0f, h.toFloat()); p.close()
                    c.drawPath(p, paint)
                }
            }
            1 -> { // Lone figure in a beam
                paint.shader = RadialGradient(w * 0.5f, h * 0.3f, w * 0.7f, hsv(hue + 30, 0.2f, 1f), 0, Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
                paint.shader = null
                paint.color = dark
                c.drawCircle(w * 0.5f, h * 0.42f, w * 0.07f, paint)
                val p = Path()
                p.moveTo(w * 0.40f, h * 0.48f); p.lineTo(w * 0.60f, h * 0.48f)
                p.lineTo(w * 0.68f, h * 0.82f); p.lineTo(w * 0.32f, h * 0.82f); p.close()
                c.drawPath(p, paint)
            }
            2 -> { // Stripes
                for (k in 0 until 9) {
                    paint.color = if (k % 2 == 0) accent else dark
                    c.save(); c.rotate(-28f, w / 2f, h / 2f)
                    c.drawRect(-w.toFloat(), h * (k / 9f), w * 2f, h * (k / 9f + 0.05f), paint)
                    c.restore()
                }
            }
            3 -> { // City
                var x = 0f
                while (x < w) {
                    val bw = w * (0.08f + 0.1f * r.nextFloat())
                    val bh = h * (0.2f + 0.35f * r.nextFloat())
                    paint.color = dark
                    c.drawRect(x, h - bh, x + bw, h.toFloat(), paint)
                    paint.color = hsv(45f, 0.5f, 0.95f)
                    for (k in 0 until 10) c.drawRect(x + bw * r.nextFloat() * 0.8f, h - bh * (0.1f + 0.85f * r.nextFloat()), x + bw * 0.95f, h - bh * 0.1f, Paint().apply { color = hsv(45f, 0.5f, 0.9f); alpha = 18 })
                    x += bw * 1.05f
                }
                paint.color = accent
                c.drawCircle(w * 0.72f, h * 0.2f, w * 0.12f, paint)
            }
            4 -> { // Rings
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = w * 0.03f
                for (k in 0 until 7) {
                    paint.color = if (k % 2 == 0) accent else hsv(hue, 0.3f, 1f)
                    c.drawCircle(w * 0.5f, h * 0.45f, w * (0.06f + 0.07f * k), paint)
                }
                paint.style = Paint.Style.FILL
            }
            else -> { // Two faces as discs
                paint.color = hsv(hue + 20, 0.4f, 0.95f)
                c.drawCircle(w * 0.36f, h * 0.36f, w * 0.26f, paint)
                paint.color = accent
                paint.alpha = 220
                c.drawCircle(w * 0.66f, h * 0.50f, w * 0.24f, paint)
                paint.alpha = 255
            }
        }
        val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
        text.typeface = when (r.nextInt(4)) {
            0 -> Typeface.create("serif", Typeface.BOLD)
            1 -> Typeface.create("sans-serif-black", Typeface.NORMAL)
            2 -> Typeface.create("sans-serif-condensed", Typeface.BOLD)
            else -> Typeface.create("casual", Typeface.BOLD)
        }
        text.textSize = w * 0.15f
        text.color = if (light) dark else Color.WHITE
        text.setShadowLayer(w * 0.02f, 0f, w * 0.01f, if (light) 0x55FFFFFF else 0xAA000000.toInt())
        val layout = StaticLayout.Builder.obtain(title.uppercase(), 0, title.length, text, (w * 0.9f).toInt())
            .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).setMaxLines(3).build()
        c.save()
        c.translate(w * 0.05f, if (r.nextBoolean()) h * 0.06f else h * 0.95f - layout.height)
        layout.draw(c)
        c.restore()
        return b
    }

    fun back(title: String): Bitmap {
        val w = 512; val h = 768
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(0xFF1B1622.toInt())
        val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
        text.color = 0xFFF6E9D2.toInt()
        text.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        text.textSize = 54f
        c.save(); c.translate(36f, 40f)
        var l = StaticLayout.Builder.obtain(title, 0, title.length, text, w - 72).build()
        l.draw(c); c.translate(0f, l.height + 26f)
        text.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        text.textSize = 26f
        text.color = 0xFFCFC2B4.toInt()
        val blurb = "Nobody in town remembers who built it. When the lights come on for the first time in forty years, three friends " +
            "have one night to find out why, and to be home before the last bus.\n\n1994   PG   1 h 38 min\n\nOne disc. Please rewind anyway."
        l = StaticLayout.Builder.obtain(blurb, 0, blurb.length, text, w - 72).setLineSpacing(6f, 1f).build()
        l.draw(c)
        c.restore()
        return b
    }
}
