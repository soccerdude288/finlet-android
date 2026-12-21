package app.finlet.storelab

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import app.finlet.store3d.StoreConfig
import app.finlet.store3d.StoreListener
import app.finlet.store3d.StoreView
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Walks a demo store with a D-pad (up/down walk, left/right turn, OK picks up
 * and turns over, Back puts down), or flies through it and prints frame times.
 *
 *   am start -n app.finlet.storelab/.LabActivity --ei boxes 800 --ez fly true
 *   --es pose x,z,yawDeg,pitchDeg   stand there       --ei hold 12   hold a box (--ez back true)
 *   --ei height 720                 fixed resolution  --ei msaa 0    no antialiasing
 *   --ei fps 30                     cap               --ez art false no covers
 *   --ez detach true                take the view out and put it back after 9 s
 *   --ez hud true                   numbers on screen --ei churn 10  open and close ten times
 */
class LabActivity : Activity(), StoreListener, Choreographer.FrameCallback {
    private lateinit var root: FrameLayout
    private var store: StoreView? = null
    private lateinit var layout: LabLayout
    private var hud: TextView? = null
    private var artists = Executors.newFixedThreadPool(2)
    private var opened = 0L
    private var firstFrame = 0L

    private var x = 0f; private var z = 0f; private var yaw = 0f; private var pitch = 0f
    private var speed = 0f; private var turn = 0f
    private val down = HashSet<Int>()
    private var highlight = -1
    private var held = -1
    private var back = false
    private var fly = false
    private var flyTime = 0f
    private var flyLaps = 0
    private var wantArt = true
    private var last = 0L
    private var posed = false
    private var artCount = 0
    private var hudAt = 0L
    private var running = false
    private var overlayBusy = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        root = FrameLayout(this)
        setContentView(root)
        open()
    }

    override fun onNewIntent(i: android.content.Intent) {
        super.onNewIntent(i)
        // Back from the launcher: the same store goes on.
        if (i.extras == null) return
        setIntent(i)
        closeStore()
        open()
    }

    private fun open() {
        val count = intent.getIntExtra("boxes", 800)
        opened = SystemClock.uptimeMillis()
        firstFrame = 0
        wantArt = intent.getBooleanExtra("art", true)
        fly = intent.getBooleanExtra("fly", false)
        flyTime = 0f
        flyLaps = 0
        artCount = 0
        held = intent.getIntExtra("hold", -1)
        back = intent.getBooleanExtra("back", false)
        overlayBusy = intent.getBooleanExtra("overlay", false)
        layout = LabLayout(count)
        x = layout.spawn[0]; z = layout.spawn[1]; yaw = layout.spawn[2]; pitch = 0f
        posed = false
        intent.getStringExtra("pose")?.split(',')?.map { it.trim().toFloat() }?.let {
            x = it[0]; z = it[1]
            yaw = it[2] * PI.toFloat() / 180f
            pitch = it.getOrElse(3) { 0f } * PI.toFloat() / 180f
            posed = true
        }
        val view = StoreView(
            this,
            StoreConfig(
                fixedHeight = intent.getIntExtra("height", 0), antialias = intent.getIntExtra("msaa", 4),
                startHeight = intent.getIntExtra("start", 1080),
                artBudgetBytes = intent.getIntExtra("budgetMb", 40) * 1024 * 1024,
            ),
        )
        view.listener = this
        store = view
        root.addView(view, FrameLayout.LayoutParams(-1, -1))
        hud = TextView(this).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(0x80000000.toInt())
            textSize = 11f
            setPadding(12, 8, 12, 8)
            visibility = if (intent.getBooleanExtra("hud", false)) View.VISIBLE else View.GONE
        }
        root.addView(hud, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
        view.setScene(layout.scene)
        view.setCamera(x, 1.55f, z, yaw, pitch)
        val churn = intent.getIntExtra("churn", 0)
        if (intent.getBooleanExtra("detach", false)) root.postDelayed({
            // A view taken out and put back gets a new GL context: everything must be uploaded again.
            root.removeView(view)
            root.addView(view, 0, FrameLayout.LayoutParams(-1, -1))
            Log.i(TAG, "detached and put back")
        }, 9000)
        if (churn > 0) root.postDelayed({ churn(churn) }, 150)
    }

    /** Opens and closes at awkward moments, to shake out leaks and races. */
    private fun churn(left: Int) {
        closeStore()
        if (left <= 1) {
            intent.putExtra("churn", 0)
            Log.i(TAG, "churn done native=${Debug.getNativeHeapAllocatedSize() shr 20}MB")
            open()
            return
        }
        intent.putExtra("churn", left - 1)
        open()
    }

    private fun closeStore() {
        val v = store ?: return
        store = null
        v.release()
        root.removeAllViews()
    }

    override fun onResume() {
        super.onResume()
        store?.onResume()
        running = true
        last = 0
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun onPause() {
        super.onPause()
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
        store?.onPause()
    }

    override fun onDestroy() {
        closeStore()
        artists.shutdownNow()
        super.onDestroy()
    }

    // The store's listener

    override fun onFirstFrame() {
        firstFrame = SystemClock.uptimeMillis()
        Log.i(TAG, "first frame ${firstFrame - opened} ms after open, boxes=${layout.scene.boxes.size} prepare=${store?.takeStats()?.prepareMillis} ms")
        if (held >= 0) hold(held)
    }

    override fun onArtWanted(box: Int, width: Int) {
        if (!wantArt) {
            store?.setArt(box, null)
            return
        }
        val view = store ?: return
        val title = layout.titles[box]
        artists.execute {
            val cover = LabArt.cover(box, title, if (width > 128) 256 else 160)
            view.setArt(box, cover)
            if (++artCount % 250 == 0 || artCount == layout.scene.boxes.size) {
                Log.i(TAG, "covers delivered $artCount at ${SystemClock.uptimeMillis() - opened} ms")
            }
        }
    }

    override fun onHeldSettled(box: Int) {
        Log.i(TAG, "held $box settled")
    }

    override fun onFailed(error: Throwable) {
        Log.e(TAG, "store failed", error)
    }

    private fun hold(box: Int) {
        held = box
        val v = store ?: return
        v.setHeld(box, back, shift = intent.getFloatExtra("shift", -0.28f))
        if (box < 0) return
        val title = layout.titles[box]
        artists.execute {
            val front = LabArt.cover(box, title, 512)
            val backArt = LabArt.back(title)
            v.post { v.setHeldArt(box, front, backArt) }
        }
    }

    // Input

    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                down.add(code)
                fly = false
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (held >= 0) {
                    back = !back
                    store?.setHeld(held, back)
                } else if (highlight >= 0) {
                    back = false
                    hold(highlight)
                }
                return true
            }
            KeyEvent.KEYCODE_BACK -> if (held >= 0) {
                held = -1
                store?.setHeld(-1)
                return true
            }
        }
        return super.onKeyDown(code, e)
    }

    override fun onKeyUp(code: Int, e: KeyEvent): Boolean {
        down.remove(code)
        return super.onKeyUp(code, e)
    }

    override fun doFrame(now: Long) {
        if (!running) return
        Choreographer.getInstance().postFrameCallback(this)
        frame(now)
    }

    private fun frame(now: Long) {
        val dt = if (last == 0L) 0.016f else ((now - last) / 1e9f).coerceAtMost(0.05f)
        last = now
        val v = store ?: return
        if (firstFrame == 0L) return
        if (fly) {
            if (SystemClock.uptimeMillis() - firstFrame > intent.getIntExtra("settle", 3000)) flyStep(v, dt)
        } else if (held < 0) {
            walk(dt)
        }
        v.setCamera(x, 1.55f, z, yaw, pitch)
        if (held < 0) {
            highlight = pick()
            v.setHighlight(highlight)
        }
        if (overlayBusy) hud?.alpha = 0.7f + 0.3f * sin(now / 3e8f)
        if (!fly && hud?.visibility == View.VISIBLE && now - hudAt > 1_000_000_000L) {
            hudAt = now
            hud?.text = report(v)
        }
    }

    private fun walk(dt: Float) {
        val forward = (if (KeyEvent.KEYCODE_DPAD_UP in down) 1f else 0f) - (if (KeyEvent.KEYCODE_DPAD_DOWN in down) 1f else 0f)
        val side = (if (KeyEvent.KEYCODE_DPAD_LEFT in down) 1f else 0f) - (if (KeyEvent.KEYCODE_DPAD_RIGHT in down) 1f else 0f)
        speed += (forward * 2.2f - speed) * (1 - exp(-dt * 9f))
        turn += (side * 1.5f - turn) * (1 - exp(-dt * 9f))
        if (speed * speed < 1e-4f && forward == 0f) speed = 0f
        if (turn * turn < 1e-4f && side == 0f) turn = 0f
        yaw += turn * dt
        val nx = x - sin(yaw) * speed * dt
        val nz = z - cos(yaw) * speed * dt
        val r = layout.scene.room
        if (free(nx, z)) x = nx.coerceIn(r.minX + 0.9f, r.maxX - 0.9f)
        if (free(x, nz)) z = nz.coerceIn(r.minZ + 0.9f, r.maxZ - 0.9f)
    }

    private fun free(px: Float, pz: Float): Boolean =
        layout.solids.none { px > it[0] - 0.35f && px < it[2] + 0.35f && pz > it[1] - 0.25f && pz < it[3] + 0.25f }

    private fun pick(): Int {
        if (fly) return -1
        var best = -1
        var score = 0.975f
        val fx = -sin(yaw) * cos(pitch); val fy = sin(pitch); val fz = -cos(yaw) * cos(pitch)
        val boxes = layout.scene.boxes
        for (i in boxes.indices) {
            val b = boxes[i]
            val dx = b.x - x; val dy = b.y - 1.5f; val dz = b.z - z
            val d2 = dx * dx + dy * dy + dz * dz
            if (d2 > 9f || dx * sin(b.yaw) + dz * cos(b.yaw) > 0f) continue
            val k = (dx * fx + dy * fy + dz * fz) / sqrt(d2)
            if (k > score) { score = k; best = i }
        }
        return best
    }

    private fun flyStep(v: StoreView, dt: Float) {
        if (flyTime == 0f) v.takeStats()
        flyTime += dt
        val speed = 1.7f
        var along = flyTime * speed
        val p = layout.path
        var i = 0
        while (i < p.size - 1) {
            val d = hypot(p[i + 1][0] - p[i][0], p[i + 1][1] - p[i][1])
            if (along < d) break
            along -= d
            i++
        }
        if (i >= p.size - 1) {
            flyLaps++
            print(v)
            flyTime = 0f
            if (flyLaps >= intent.getIntExtra("laps", 1)) {
                fly = false
                Log.i(TAG, "flythrough done")
            }
            return
        }
        val d = hypot(p[i + 1][0] - p[i][0], p[i + 1][1] - p[i][1])
        val t = along / d
        x = p[i][0] + (p[i + 1][0] - p[i][0]) * t
        z = p[i][1] + (p[i + 1][1] - p[i][1]) * t
        // Look along the way, swinging to the shelves on each side.
        val ahead = atan2(-(p[i + 1][0] - p[i][0]), -(p[i + 1][1] - p[i][1]))
        val want = ahead + 0.95f * sin(flyTime * 0.55f)
        var delta = want - yaw
        while (delta > PI) delta -= 2 * PI.toFloat()
        while (delta < -PI) delta += 2 * PI.toFloat()
        yaw += delta * (1 - exp(-dt * 3f))
        pitch = 0.10f * sin(flyTime * 0.4f)
    }

    private fun print(v: StoreView) {
        val s = v.takeStats()
        val gaps = s.frames.gap.filter { it > 0 }.sorted()
        if (gaps.isEmpty()) return
        fun ms(n: Long) = "%.1f".format(n / 1e6)
        fun p(q: Double) = ms(gaps[((gaps.size - 1) * q).toInt()])
        val late = gaps.count { it > 25_000_000L }
        val cpu = s.frames.cpu.sorted()
        Log.i(
            TAG,
            "FLY boxes=${layout.scene.boxes.size} frames=${gaps.size} mean=${"%.1f".format(1e9 / gaps.average())}fps " +
                "p50=${p(0.5)} p90=${p(0.9)} p95=${p(0.95)} p99=${p(0.99)} max=${p(1.0)} over25ms=$late " +
                "cpu p50=${ms(cpu[cpu.size / 2])} p99=${ms(cpu[cpu.size * 99 / 100])} " + tail(s),
        )
    }

    private fun report(v: StoreView): String {
        val s = v.takeStats()
        return "frames ${s.frames.gap.size}  " + tail(s) +
            " pose %.1f,%.1f,%.0f".format(x, z, yaw * 180 / PI)
    }

    private fun tail(s: app.finlet.store3d.StoreStats) =
        "height=${s.surfaceHeight} draws=${s.drawCalls} boxes=${s.boxes} tris=${s.triangles} gpuMB=${s.gpuBytes shr 20} covers=$artCount"

    companion object {
        const val TAG = "StoreLab"
    }
}
