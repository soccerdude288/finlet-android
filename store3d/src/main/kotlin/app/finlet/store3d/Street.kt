package app.finlet.store3d

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.sin

/**
 * What is outside: a small-town street just after sunset. Drawn once as a
 * strip that repeats sideways; the window's depth comes from parallax.
 */
internal object Street {
    const val WIDTH = 1024
    const val HEIGHT = 512
    private const val GROUND = HEIGHT - 70f

    fun draw(): Bitmap {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.RGB_565)
        val c = Canvas(bitmap)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        val w = WIDTH.toFloat()
        val horizon = 356f
        p.shader = LinearGradient(
            0f, 0f, 0f, horizon,
            intArrayOf(0xFF1B1840.toInt(), 0xFF4A3070.toInt(), 0xFFB2566F.toInt(), 0xFFF08A58.toInt(), 0xFFFFC27A.toInt()),
            floatArrayOf(0f, 0.36f, 0.64f, 0.86f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawRect(0f, 0f, w, HEIGHT.toFloat(), p)
        // Thin clouds, lit from below. Drawn at both ends so the strip joins up.
        for (i in 0 until 9) {
            val y = 96f + i * 24f + 10f * sin(i * 2.1f)
            val x = (i * 389f) % w
            val len = 150f + (i * 97) % 170
            for (off in floatArrayOf(0f, -w)) {
                p.shader = LinearGradient(
                    x + off, 0f, x + off + len, 0f, intArrayOf(0x00FFC09A, 0x3AFFC09A, 0x00FFC09A), null, Shader.TileMode.CLAMP,
                )
                c.drawOval(RectF(x + off, y, x + off + len, y + 7f + i % 3 * 4), p)
            }
        }
        p.shader = null
        ridge(c, p, horizon - 60f, 22f, 2, 0xFF5E3B6C.toInt())
        ridge(c, p, horizon - 34f, 13f, 5, 0xFF452B58.toInt())

        val widths = intArrayOf(150, 118, 184, 128, 168, 140, 136)
        var x = 0f
        for (i in widths.indices) {
            shop(c, p, x, minOf(widths[i].toFloat(), w - x), 104f + (i * 58) % 68, i)
            x += widths[i]
        }
        // Far pavement and road.
        p.color = 0xFF56435C.toInt()
        c.drawRect(0f, GROUND, w, GROUND + 14f, p)
        p.shader = LinearGradient(0f, GROUND + 14f, 0f, HEIGHT.toFloat(), 0xFF2C2438.toInt(), 0xFF211B2C.toInt(), Shader.TileMode.CLAMP)
        c.drawRect(0f, GROUND + 14f, w, HEIGHT.toFloat(), p)
        p.shader = null
        // Light from the shopfronts on the wet road.
        for (i in 0 until 4) glow(c, p, 70f + i * 290f, GROUND + 26f, 90f, 0x40FFC070, 0.35f)

        for (post in floatArrayOf(120f, 505f, 850f)) {
            p.color = 0xFF1A1420.toInt()
            c.drawRect(post - 2f, 196f, post + 2f, GROUND + 8f, p)
            c.drawRect(post - 2f, 194f, post + 26f, 198f, p)
            glow(c, p, post + 24f, 202f, 74f, 0x70FFC274, 1f)
            glow(c, p, post + 24f, 202f, 13f, 0xFFFFF0D0.toInt(), 1f)
        }
        // A car going each way.
        car(c, p, 300f, 0xFF3A2C4E.toInt(), 0xFFFFE9C4.toInt())
        car(c, p, 690f, 0xFF2E3550.toInt(), 0xFFFF5545.toInt())
        return bitmap
    }

    private fun ridge(c: Canvas, p: Paint, y: Float, height: Float, waves: Int, color: Int) {
        val path = Path()
        path.moveTo(0f, HEIGHT.toFloat())
        for (i in 0..128) {
            val a = (i / 128.0 * 2 * PI)
            val h = sin(a * waves) * 0.55 + sin(a * (waves * 2 + 1) + 1) * 0.3 + sin(a * (waves * 5) + 2) * 0.15
            path.lineTo(WIDTH * i / 128f, y - height * h.toFloat())
        }
        path.lineTo(WIDTH.toFloat(), HEIGHT.toFloat())
        path.close()
        p.color = color
        c.drawPath(path, p)
    }

    private fun shop(c: Canvas, p: Paint, x: Float, w: Float, tall: Float, kind: Int) {
        val top = GROUND - tall
        val random = java.util.Random(kind * 31L + 5)
        val bodies = intArrayOf(0xFF34253F.toInt(), 0xFF2B2238.toInt(), 0xFF3C2A40.toInt(), 0xFF2F2440.toInt())
        p.color = bodies[kind % 4]
        c.drawRect(x, top, x + w, GROUND, p)
        p.color = 0xFF221A2E.toInt()
        c.drawRect(x, top - 5f, x + w, top + 2f, p)
        val warm = intArrayOf(0xFFFFD08A.toInt(), 0xFFFFB464.toInt(), 0xFFC2D6DC.toInt())
        var y = top + 14f
        while (y + 24f < GROUND - 64f) {
            val n = (w / 30f).toInt()
            for (i in 0 until n) {
                val wx = x + (i + 0.5f) * w / n - 7f
                p.color = if (random.nextFloat() < 0.5f) warm[random.nextInt(3)] else 0xFF3A3050.toInt()
                c.drawRoundRect(RectF(wx, y, wx + 14f, y + 22f), 2f, 2f, p)
                p.color = 0xFF231B2E.toInt()
                c.drawRect(wx, y + 10f, wx + 14f, y + 11.5f, p)
            }
            y += 38f
        }
        val glass = GROUND - 48f
        val open = kind % 2 == 0
        val color = warm[kind % 3]
        if (open) {
            p.shader = LinearGradient(0f, glass, 0f, GROUND, dim(color, 0.62f), color, Shader.TileMode.CLAMP)
        } else {
            p.color = 0xFF2A2238.toInt()
        }
        c.drawRect(x + 10f, glass, x + w - 10f, GROUND - 5f, p)
        p.shader = null
        p.color = 0xFF231B2E.toInt()
        val panes = (w / 44f).toInt().coerceAtLeast(2)
        for (i in 0..panes) {
            val px = x + 10f + (w - 20f) * i / panes
            c.drawRect(px - 1.5f, glass, px + 1.5f, GROUND - 5f, p)
        }
        val awnings = intArrayOf(0xFF9A403E.toInt(), 0xFF2F7773.toInt(), 0xFFA8762F.toInt())
        val a = awnings[kind % 3]
        val stripes = (w / 11f).toInt()
        for (i in 0 until stripes) {
            p.color = if (i % 2 == 0) a else dim(0xFFD9C7B0.toInt(), 0.62f)
            c.drawRect(x + 6f + (w - 12f) * i / stripes, glass - 14f, x + 6f + (w - 12f) * (i + 1) / stripes + 0.5f, glass + 2f, p)
        }
        if (open) glow(c, p, x + w / 2, GROUND - 10f, w * 0.5f, 0x38FFC274, 0.5f)
    }

    private fun car(c: Canvas, p: Paint, x: Float, color: Int, lamp: Int) {
        val y = GROUND + 30f
        p.color = color
        c.drawRoundRect(RectF(x, y - 20f, x + 92f, y), 9f, 9f, p)
        val cabin = Path()
        cabin.moveTo(x + 18f, y - 18f); cabin.lineTo(x + 32f, y - 36f)
        cabin.lineTo(x + 64f, y - 36f); cabin.lineTo(x + 78f, y - 18f); cabin.close()
        c.drawPath(cabin, p)
        p.color = 0xFF15111C.toInt()
        c.drawCircle(x + 20f, y, 8f, p)
        c.drawCircle(x + 72f, y, 8f, p)
        glow(c, p, x + 92f, y - 12f, 34f, (lamp and 0xFFFFFF) or 0x66000000, 0.7f)
        glow(c, p, x + 91f, y - 12f, 7f, lamp, 1f)
    }

    private fun glow(c: Canvas, p: Paint, x: Float, y: Float, r: Float, color: Int, squash: Float) {
        for (off in intArrayOf(0, WIDTH, -WIDTH)) {
            if (x + off + r < 0 || x + off - r > WIDTH) continue
            c.save()
            c.translate(x + off, y)
            c.scale(1f, squash)
            p.shader = RadialGradient(0f, 0f, r, intArrayOf(color, (color and 0xFFFFFF) or ((Color.alpha(color) / 3) shl 24), color and 0xFFFFFF), floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(0f, 0f, r, p)
            c.restore()
        }
        p.shader = null
    }

    private fun dim(color: Int, k: Float): Int =
        Color.rgb((Color.red(color) * k).toInt(), (Color.green(color) * k).toInt(), (Color.blue(color) * k).toInt())
}
