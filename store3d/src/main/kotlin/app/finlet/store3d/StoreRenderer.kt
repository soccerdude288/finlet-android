package app.finlet.store3d

import android.opengl.GLES30 as GL
import android.opengl.GLSurfaceView
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * The GL side. Everything here runs on the GL thread except the few methods
 * marked otherwise, which hand values over under [inbox].
 */
internal class StoreRenderer(private val host: Host) : GLSurfaceView.Renderer {
    /** What the renderer asks of the view. Called on the GL thread. */
    interface Host {
        fun requestFrame()
        fun onFirstFrame()
        fun onContext(epoch: Int, maxLayers: Int)
        fun onSized(width: Int, height: Int)
        /** The controller chose another surface height. */
        fun onLevel(height: Int)
        fun onHeldSettled(box: Int)
        fun onFailed(error: Throwable)
    }

    /** Values set by the main thread, read once a frame. */
    private val inbox = Any()
    private val nextPose = CameraPose()
    private var nextHighlight = -1
    private var nextHeld = -1
    private var nextBack = false
    private var nextShift = 0f
    private var nextFill = 0.66f
    private var nextPrepared: PreparedStore? = null
    private var nextPipeline: ArtPipeline? = null
    private var nextBudget: TextureBudget? = null
    private var dropScene = false
    private class HeldArt(val box: Int, val front: ByteBuffer?, val back: ByteBuffer)
    private var nextHeldArt: HeldArt? = null

    @Volatile var controller: ResolutionController? = null

    /** Reduced motion: cases jump. */
    @Volatile var still = false

    // Frame state
    private val pose = CameraPose()
    private var highlight = -1
    private var held = -1
    private var shift = 0f
    private var fill = 0.66f
    private var prepared: PreparedStore? = null
    private var pipeline: ArtPipeline? = null
    private var budget: TextureBudget? = null
    private var loaded = false
    private var epoch = 0
    private var width = 1
    private var height = 1
    private var aspect = 16f / 9f
    private var fade = 0f
    private var firstFrame = false
    private var announced: PreparedStore? = null

    /** Once something has failed, nothing more is drawn until there is a new context. */
    private val guard = GlGuard { e ->
        runCatching { Log.e(TAG, "drawing the store", e) }
        // The host takes the view away; what can go at once, does.
        pipeline = null
        stream = FloatArray(0)
        host.onFailed(e)
    }

    /**
     * Any thread: the view is leaving, and its main thread is about to wait for
     * this one. Long work looks here between its parts and gives up.
     */
    @Volatile var quit = false

    private fun orQuit() {
        if (quit) throw InterruptedException("the store closed")
    }

    // GL objects
    private var programStatic: Program? = null
    private lateinit var programFloor: Program
    private lateinit var programNear: Program
    private lateinit var programFar: Program
    private lateinit var programFlat: Program
    private lateinit var programActor: Program
    private lateinit var programActorFlat: Program
    private lateinit var programSign: Program
    private lateinit var programStreet: Program
    private lateinit var programGlow: Program
    private lateinit var programGlass: Program
    private val near = CaseMesh.near()
    private val far = CaseMesh.far()
    private var nearVertices = 0
    private var nearIndices = 0
    private var farVertices = 0
    private var farIndices = 0
    private var staticArray = 0
    private var floorArray = 0
    private var signArray = 0
    private var haloArray = 0
    private var glassArray = 0
    private var streetArray = 0
    private var actorArray = 0
    private var glowArray = 0
    private var glowBuffer = 0
    private val glowData = GlUtil.floatBuffer(4 * BakedStore.HALO_FLOATS)
    private val glowFloats = FloatArray(4 * BakedStore.HALO_FLOATS)
    private val sceneBuffers = ArrayList<Int>()
    private val sceneArrays = ArrayList<Int>()
    private val sceneTextures = ArrayList<Int>()
    private var materialTexture = 0
    private var lightTexture = 0
    private var signTexture = 0
    private var streetTexture = 0
    private var heldTexture = 0
    private var heldTextureBox = -1
    private var heldFrontReady = false
    private var heldBackReady = false
    private val instanceBuffers = IntArray(RING)
    private val nearArrays = IntArray(RING)
    private val farArrays = IntArray(RING)
    private var ring = 0
    private var anisotropy = 0f
    private var sceneBytes = 0

    // Per box
    private var baseSlot = IntArray(0)
    private var detailSlot = IntArray(0)
    private var flatColor = FloatArray(0)
    private var basePages = ArtPages(TextureBudget.BASE, 0, 1)
    private var detailPages = ArtPages(TextureBudget.DETAIL, 0, 1)
    private val actors = Array(4) { BoxActor() }

    // Batching scratch
    private var keyCount = IntArray(0)
    private var keyStart = IntArray(0)
    private var drawList = IntArray(0)
    private var drawKey = IntArray(0)
    private var stream = FloatArray(0)
    private var streamBuffer: FloatBuffer = GlUtil.floatBuffer(1)

    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private val vp = FloatArray(16)
    private val model = FloatArray(16)

    // Timing
    private var lastStart = 0L
    private var lastRequested = false
    private var frameCount = 0L
    val times: FrameTimes = FrameTimes()
    private var drawCalls = 0
    private var triangles = 0
    /** Of the last whole frame. */
    @Volatile var frameDraws = 0
        private set
    @Volatile var frameTriangles = 0
        private set
    @Volatile var drawnBoxes = 0
        private set
    @Volatile var textureBytes = 0
        private set

    // Main thread

    /** True when the pose really changed. */
    fun setCamera(x: Float, y: Float, z: Float, yaw: Float, pitch: Float, fov: Float): Boolean = synchronized(inbox) {
        val p = nextPose
        val changed = p.x != x || p.y != y || p.z != z || p.yaw != yaw || p.pitch != pitch || p.fov != fov
        p.x = x; p.y = y; p.z = z; p.yaw = yaw; p.pitch = pitch; p.fov = fov
        changed
    }

    fun cameraAt(): FloatArray = synchronized(inbox) { floatArrayOf(nextPose.x, nextPose.z, nextPose.yaw) }

    fun setHighlight(box: Int): Boolean = synchronized(inbox) {
        (nextHighlight != box).also { nextHighlight = box }
    }

    fun setHeld(box: Int, back: Boolean, shift: Float, fill: Float): Boolean = synchronized(inbox) {
        val changed = nextHeld != box || nextBack != back || nextShift != shift || nextFill != fill
        nextHeld = box; nextBack = back; nextShift = shift; nextFill = fill
        changed
    }

    /** Any thread: painted sides for the held case. */
    fun setHeldArt(box: Int, front: IntArray?, back: IntArray) {
        val art = HeldArt(box, front?.let(::rgba), rgba(back))
        synchronized(inbox) { nextHeldArt = art }
        host.requestFrame()
    }

    private fun rgba(p: IntArray): ByteBuffer {
        val swapped = IntArray(p.size)
        for (i in p.indices) {
            val c = p[i]
            swapped[i] = (c and 0xFF00FF00.toInt()) or ((c shr 16) and 255) or ((c and 255) shl 16)
        }
        val b = ByteBuffer.allocateDirect(p.size * 4).order(ByteOrder.nativeOrder())
        b.asIntBuffer().put(swapped)
        return b
    }

    fun setScene(p: PreparedStore, art: ArtPipeline, texture: TextureBudget) {
        synchronized(inbox) {
            nextPrepared = p
            nextPipeline = art
            nextBudget = texture
            dropScene = false
        }
    }

    fun clearScene() {
        synchronized(inbox) {
            nextPrepared = null
            nextPipeline = null
            nextHeldArt = null
            nextHeld = -1
            nextHighlight = -1
            dropScene = true
        }
    }

    // GL thread

    override fun onSurfaceCreated(unused: GL10?, config: EGLConfig?) {
        // A new context: every name from before is gone, so nothing is deleted.
        guard.reset()
        epoch++
        loaded = false
        lastStart = 0L
        sceneBuffers.clear(); sceneArrays.clear(); sceneTextures.clear()
        heldTexture = 0; heldTextureBox = -1; heldFrontReady = false; heldBackReady = false
        guard.run {
            createShared()
            val max = IntArray(1)
            GL.glGetIntegerv(GL.GL_MAX_ARRAY_TEXTURE_LAYERS, max, 0)
            GlUtil.check("create")
            host.onContext(epoch, max[0])
        }
    }

    private fun createShared() {
        val extensions = GL.glGetString(GL.GL_EXTENSIONS) ?: ""
        anisotropy = 0f
        if (extensions.contains("GL_EXT_texture_filter_anisotropic")) {
            val m = FloatArray(1)
            GL.glGetFloatv(0x84FF, m, 0)
            anisotropy = minOf(4f, m[0])
        }
        programStatic = program(Shaders.STATIC_VERTEX, Shaders.STATIC_FRAGMENT)
        programFloor = program(Shaders.FLOOR_VERTEX, Shaders.FLOOR_FRAGMENT)
        programNear = program(Shaders.CASE_VERTEX, Shaders.CASE_ART_FRAGMENT)
        programFar = program(Shaders.CASE_VERTEX, Shaders.CASE_FAR_FRAGMENT)
        programFlat = program(Shaders.CASE_VERTEX, Shaders.CASE_FLAT_FRAGMENT)
        programActor = program(Shaders.ACTOR_VERTEX, Shaders.ACTOR_ART_FRAGMENT)
        programActorFlat = program(Shaders.ACTOR_VERTEX, Shaders.CASE_FLAT_FRAGMENT)
        programSign = program(Shaders.PICTURE_VERTEX, Shaders.SIGN_FRAGMENT)
        programStreet = program(Shaders.PICTURE_VERTEX, Shaders.STREET_FRAGMENT)
        programGlow = program(Shaders.GLOW_VERTEX, Shaders.GLOW_FRAGMENT)
        programGlass = program(Shaders.GLOW_VERTEX, Shaders.GLASS_FRAGMENT)

        GL.glBindVertexArray(0)
        nearVertices = GlUtil.buffer(GL.GL_ARRAY_BUFFER, GlUtil.floats(near.vertices))
        farVertices = GlUtil.buffer(GL.GL_ARRAY_BUFFER, GlUtil.floats(far.vertices))
        nearIndices = GlUtil.buffer(GL.GL_ELEMENT_ARRAY_BUFFER, shorts(near.indices))
        farIndices = GlUtil.buffer(GL.GL_ELEMENT_ARRAY_BUFFER, shorts(far.indices))

        actorArray = GlUtil.vertexArray()
        caseAttributes(nearVertices)
        GL.glBindBuffer(GL.GL_ELEMENT_ARRAY_BUFFER, nearIndices)

        glowArray = GlUtil.vertexArray()
        val id = IntArray(1)
        GL.glGenBuffers(1, id, 0)
        glowBuffer = id[0]
        GL.glBindBuffer(GL.GL_ARRAY_BUFFER, glowBuffer)
        GL.glBufferData(GL.GL_ARRAY_BUFFER, glowFloats.size * 4, null, GL.GL_DYNAMIC_DRAW)
        haloAttributes()
        GL.glBindVertexArray(0)

        GL.glEnable(GL.GL_DEPTH_TEST)
        GL.glEnable(GL.GL_CULL_FACE)
        GL.glDisable(GL.GL_DITHER)
        GL.glPixelStorei(GL.GL_UNPACK_ALIGNMENT, 1)
        GlUtil.probeEtc()
    }

    private fun program(vertex: String, fragment: String): Program {
        orQuit()
        return Program(vertex, fragment)
    }

    private fun shorts(s: ShortArray): ByteBuffer {
        val b = ByteBuffer.allocateDirect(s.size * 2).order(ByteOrder.nativeOrder())
        b.asShortBuffer().put(s)
        return b
    }

    private fun caseAttributes(buffer: Int) {
        GL.glBindBuffer(GL.GL_ARRAY_BUFFER, buffer)
        GlUtil.attribute(0, 3, GL.GL_FLOAT, false, CaseMesh.FLOATS * 4, 0)
        GlUtil.attribute(1, 4, GL.GL_FLOAT, false, CaseMesh.FLOATS * 4, 12)
    }

    private fun haloAttributes() {
        val stride = BakedStore.HALO_FLOATS * 4
        GlUtil.attribute(0, 3, GL.GL_FLOAT, false, stride, 0)
        GlUtil.attribute(1, 2, GL.GL_FLOAT, false, stride, 12)
        GlUtil.attribute(2, 3, GL.GL_FLOAT, false, stride, 20)
    }

    override fun onSurfaceChanged(unused: GL10?, w: Int, h: Int) {
        width = w
        height = h
        aspect = w.toFloat() / maxOf(1, h)
        guard.run {
            GL.glViewport(0, 0, w, h)
            host.onSized(w, h)
        }
    }

    override fun onDrawFrame(unused: GL10?) {
        orQuit()
        guard.run { frame() }
        // Dark rather than half a shop, while the host puts something else there.
        if (guard.failed) runCatching {
            GL.glClearColor(0.05f, 0.03f, 0.06f, 1f)
            GL.glClear(GL.GL_COLOR_BUFFER_BIT)
        }
    }

    private fun frame() {
        val start = System.nanoTime()
        val cpuStart = android.os.Debug.threadCpuTimeNanos()
        val gap = if (lastStart == 0L) 0L else start - lastStart
        // Frames further apart than this are not one movement.
        val continuous = gap in 1..150_000_000L
        val dt = if (continuous) minOf(gap / 1e9f, 0.05f) else 0.016f
        lastStart = start

        val heldArt: HeldArt?
        val back: Boolean
        synchronized(inbox) {
            pose.set(nextPose)
            highlight = nextHighlight
            held = nextHeld
            back = nextBack
            shift = nextShift
            fill = nextFill
            heldArt = nextHeldArt
            nextHeldArt = null
            if (dropScene) {
                dropScene = false
                unload()
            }
            val p = nextPrepared
            if (p != null && (p !== prepared || !loaded)) {
                if (p !== prepared) unload()
                prepared = p
                pipeline = nextPipeline
                budget = nextBudget
            }
        }
        val p = prepared
        if (p == null) {
            GL.glClearColor(0.035f, 0.024f, 0.045f, 1f)
            GL.glClear(GL.GL_COLOR_BUFFER_BIT or GL.GL_DEPTH_BUFFER_BIT)
            return
        }
        if (!loaded) {
            load(p)
            // Only a new store fades in; one that lost its context just comes back.
            if (announced !== p) {
                announced = p
                fade = 0f
                firstFrame = true
            }
        }
        val uploadsLeft = takeUploads(!continuous || frameCount < 30)
        if (heldArt != null) takeHeldArt(heldArt)
        pipeline?.look(pose.x, pose.z, pose.yaw)
        var moving = stepActors(dt, back)
        if (fade < 1f) {
            fade = minOf(1f, fade + dt / 0.45f)
            moving = true
        }

        draw(p.baked)
        frameCount++

        times.add(if (continuous) gap else 0L, android.os.Debug.threadCpuTimeNanos() - cpuStart)

        val control = controller
        if (control != null && continuous && fade >= 1f) {
            if (control.onFrame(gap)) host.onLevel(control.height)
        }
        if (firstFrame) {
            firstFrame = false
            host.onFirstFrame()
        }
        if (moving || uploadsLeft) host.requestFrame()
    }

    // Loading

    private fun load(p: PreparedStore) {
        val b = p.baked
        val scene = b.scene
        GL.glBindVertexArray(0)

        materialTexture = GlUtil.texture(GL.GL_TEXTURE_2D_ARRAY, Program.MATERIAL, GL.GL_LINEAR_MIPMAP_LINEAR, GL.GL_REPEAT)
        sceneTextures.add(materialTexture)
        val levels = PreparedStore.levels(Materials.SIZE, Materials.SIZE)
        GlUtil.storage(levels, Materials.SIZE, Materials.SIZE, Materials.COUNT)
        if (anisotropy > 1f) GL.glTexParameterf(GL.GL_TEXTURE_2D_ARRAY, 0x84FE, anisotropy)
        for (l in 0 until Materials.COUNT) {
            orQuit()
            GlUtil.etcLayer(l, Materials.SIZE, Materials.SIZE, levels, p.materials[l].duplicate())
        }
        lightTexture = GlUtil.texture(GL.GL_TEXTURE_2D, Program.LIGHT, GL.GL_LINEAR, GL.GL_CLAMP_TO_EDGE)
        sceneTextures.add(lightTexture)
        GL.glTexImage2D(
            GL.GL_TEXTURE_2D, 0, GL.GL_RGBA8, b.floorWidth, b.floorHeight, 0, GL.GL_RGBA, GL.GL_UNSIGNED_BYTE, b.floorLight.duplicate(),
        )
        sceneBytes = p.materials.sumOf { it.capacity() } + b.floorWidth * b.floorHeight * 4 + b.bytes
        signTexture = 0
        if (p.signs.isNotEmpty()) {
            signTexture = GlUtil.texture(GL.GL_TEXTURE_2D_ARRAY, Program.ART, GL.GL_LINEAR_MIPMAP_LINEAR, GL.GL_CLAMP_TO_EDGE)
            sceneTextures.add(signTexture)
            val n = PreparedStore.levels(SignPainter.WIDTH, SignPainter.HEIGHT)
            GlUtil.storage(n, SignPainter.WIDTH, SignPainter.HEIGHT, p.signs.size)
            if (anisotropy > 1f) GL.glTexParameterf(GL.GL_TEXTURE_2D_ARRAY, 0x84FE, anisotropy)
            p.signs.forEachIndexed { l, data ->
                orQuit()
                GlUtil.etcLayer(l, SignPainter.WIDTH, SignPainter.HEIGHT, n, data.duplicate())
            }
            sceneBytes += p.signs.sumOf { it.capacity() }
        }
        streetTexture = 0
        if (p.street != null) {
            streetTexture = GlUtil.texture(GL.GL_TEXTURE_2D, Program.ART, GL.GL_LINEAR, GL.GL_REPEAT)
            sceneTextures.add(streetTexture)
            GL.glTexImage2D(
                GL.GL_TEXTURE_2D, 0, GL.GL_RGB565, Street.WIDTH, Street.HEIGHT, 0, GL.GL_RGB, GL.GL_UNSIGNED_SHORT_5_6_5, p.street.duplicate(),
            )
            sceneBytes += p.street.capacity()
        }

        orQuit()
        staticArray = array()
        own(GlUtil.buffer(GL.GL_ARRAY_BUFFER, b.vertices.duplicate()))
        GlUtil.attribute(0, 3, GL.GL_FLOAT, false, MeshBuilder.STRIDE, 0)
        GlUtil.attribute(1, 2, GL.GL_SHORT, false, MeshBuilder.STRIDE, 12)
        GlUtil.attribute(2, 4, GL.GL_UNSIGNED_BYTE, true, MeshBuilder.STRIDE, 16)
        GlUtil.attribute(3, 1, GL.GL_UNSIGNED_BYTE, false, MeshBuilder.STRIDE, 20)
        own(GlUtil.buffer(GL.GL_ELEMENT_ARRAY_BUFFER, b.indices.duplicate()))

        val r = scene.room
        floorArray = array()
        own(GlUtil.buffer(GL.GL_ARRAY_BUFFER, GlUtil.floats(floatArrayOf(
            r.minX, r.maxZ, 0f, 0f, r.maxX, r.maxZ, 0f, 0f, r.minX, r.minZ, 0f, 0f, r.maxX, r.minZ, 0f, 0f,
        ))))
        GlUtil.attribute(0, 4, GL.GL_FLOAT, false, 16, 0)

        signArray = quads(b.signQuads, BakedStore.SIGN_FLOATS, b.signCount) {
            GlUtil.attribute(0, 3, GL.GL_FLOAT, false, 24, 0)
            GlUtil.attribute(1, 3, GL.GL_FLOAT, false, 24, 12)
        }
        haloArray = quads(b.halos, BakedStore.HALO_FLOATS, b.haloCount) { haloAttributes() }
        glassArray = quads(b.glass, BakedStore.HALO_FLOATS, b.glassCount) { haloAttributes() }
        streetArray = quads(b.backdrops, BakedStore.BACKDROP_FLOATS, b.backdropCount) {
            GlUtil.attribute(0, 3, GL.GL_FLOAT, false, 20, 0)
            GlUtil.attribute(1, 2, GL.GL_FLOAT, false, 20, 12)
        }

        val n = scene.boxes.size
        val floats = maxOf(1, n) * BakedStore.BOX_FLOATS
        stream = FloatArray(floats)
        streamBuffer = GlUtil.floatBuffer(floats)
        GL.glBindVertexArray(0)
        GL.glGenBuffers(RING, instanceBuffers, 0)
        for (i in 0 until RING) {
            GL.glBindBuffer(GL.GL_ARRAY_BUFFER, instanceBuffers[i])
            GL.glBufferData(GL.GL_ARRAY_BUFFER, floats * 4, null, GL.GL_STREAM_DRAW)
            own(instanceBuffers[i])
        }
        for (i in 0 until RING) {
            nearArrays[i] = array()
            caseAttributes(nearVertices)
            instanceAttributes()
            GL.glBindBuffer(GL.GL_ELEMENT_ARRAY_BUFFER, nearIndices)
            farArrays[i] = array()
            caseAttributes(farVertices)
            instanceAttributes()
            GL.glBindBuffer(GL.GL_ELEMENT_ARRAY_BUFFER, farIndices)
        }
        GL.glBindVertexArray(0)

        val t = budget ?: TextureBudget(n, 256, 1 shl 25)
        baseSlot = IntArray(n) { -1 }
        detailSlot = IntArray(n) { -1 }
        flatColor = FloatArray(n * 3)
        for (i in 0 until n) {
            val c = JacketPainter.sleeve(scene.boxes[i])
            flatColor[i * 3] = ((c shr 16) and 255) / 115f
            flatColor[i * 3 + 1] = ((c shr 8) and 255) / 115f
            flatColor[i * 3 + 2] = (c and 255) / 115f
        }
        basePages = ArtPages(TextureBudget.BASE, t.baseSlots, t.basePerPage)
        detailPages = ArtPages(TextureBudget.DETAIL, t.detailSlots, t.detailPerPage)
        val keys = detailPages.count + basePages.count * 2 + 1
        keyCount = IntArray(keys)
        keyStart = IntArray(keys)
        drawList = IntArray(n)
        drawKey = IntArray(n)
        for (a in actors) a.box = -1
        loaded = true
        GlUtil.check("load")
    }

    private fun instanceAttributes() {
        for (a in 2..4) {
            GL.glEnableVertexAttribArray(a)
            GL.glVertexAttribDivisor(a, 1)
        }
    }

    private fun own(buffer: Int) {
        sceneBuffers.add(buffer)
    }

    private fun array(): Int = GlUtil.vertexArray().also { sceneArrays.add(it) }

    private inline fun quads(data: FloatArray, floats: Int, count: Int, attributes: () -> Unit): Int {
        if (count == 0) return 0
        val a = array()
        own(GlUtil.buffer(GL.GL_ARRAY_BUFFER, GlUtil.floats(data)))
        attributes()
        val index = ByteBuffer.allocateDirect(count * 12).order(ByteOrder.nativeOrder())
        for (q in 0 until count) for (k in QUAD) index.putShort((q * 4 + k).toShort())
        index.flip()
        own(GlUtil.buffer(GL.GL_ELEMENT_ARRAY_BUFFER, index))
        check(data.size == count * 4 * floats)
        return a
    }

    /** Frees a scene's GL objects. The shared programs stay. */
    private fun unload() {
        if (loaded) {
            GL.glBindVertexArray(0)
            for (i in sceneArrays) one(i) { GL.glDeleteVertexArrays(1, it, 0) }
            for (i in sceneBuffers) one(i) { GL.glDeleteBuffers(1, it, 0) }
            for (i in sceneTextures) one(i) { GL.glDeleteTextures(1, it, 0) }
            basePages.delete()
            detailPages.delete()
            if (heldTexture != 0) one(heldTexture) { GL.glDeleteTextures(1, it, 0) }
        }
        sceneArrays.clear(); sceneBuffers.clear(); sceneTextures.clear()
        heldTexture = 0; heldTextureBox = -1; heldFrontReady = false; heldBackReady = false
        loaded = false
        prepared = null
        announced = null
        pipeline = null
        for (a in actors) a.box = -1
    }

    private val oneName = IntArray(1)
    private inline fun one(name: Int, delete: (IntArray) -> Unit) {
        oneName[0] = name
        delete(oneName)
    }

    /** True when more are waiting. Few while the camera moves, more when it is still. */
    private fun takeUploads(still: Boolean): Boolean {
        val pipe = pipeline ?: return false
        var budgetLeft = if (still) 10 else 2
        val limit = System.nanoTime() + if (still) 8_000_000L else 2_000_000L
        while (budgetLeft > 0) {
            val u = pipe.poll() ?: return false
            try {
                if (u.epoch == epoch) {
                    orQuit()
                    take(u)
                    budgetLeft -= if (u.detail) 2 else 1
                }
            } finally {
                pipe.recycle(u)
            }
            if (System.nanoTime() > limit) return true
        }
        return true
    }

    private fun take(u: Upload) {
        if (u.detail) {
            if (u.evicted >= 0) detailSlot[u.evicted] = -1
            detailPages.upload(u.slot, u.data)
            detailSlot[u.box] = u.slot
        } else {
            if (u.evicted >= 0) baseSlot[u.evicted] = -1
            basePages.upload(u.slot, u.data)
            baseSlot[u.box] = u.slot
        }
    }

    private fun takeHeldArt(art: HeldArt) {
        val s = HELD
        if (heldTexture == 0) {
            heldTexture = GlUtil.texture(GL.GL_TEXTURE_2D_ARRAY, Program.ART, GL.GL_LINEAR_MIPMAP_LINEAR, GL.GL_CLAMP_TO_EDGE)
            GL.glTexStorage3D(GL.GL_TEXTURE_2D_ARRAY, s.levels, GL.GL_RGBA8, s.width, s.height, 2)
            GL.glTexParameteri(GL.GL_TEXTURE_2D_ARRAY, GL.GL_TEXTURE_MAX_LEVEL, s.levels - 1)
        } else {
            GL.glActiveTexture(GL.GL_TEXTURE0 + Program.ART)
            GL.glBindTexture(GL.GL_TEXTURE_2D_ARRAY, heldTexture)
        }
        if (heldTextureBox != art.box) {
            heldFrontReady = false
            heldBackReady = false
            heldTextureBox = art.box
        }
        if (art.front != null) {
            GL.glTexSubImage3D(GL.GL_TEXTURE_2D_ARRAY, 0, 0, 0, 0, s.width, s.height, 1, GL.GL_RGBA, GL.GL_UNSIGNED_BYTE, art.front)
            heldFrontReady = true
        }
        GL.glTexSubImage3D(GL.GL_TEXTURE_2D_ARRAY, 0, 0, 0, 1, s.width, s.height, 1, GL.GL_RGBA, GL.GL_UNSIGNED_BYTE, art.back)
        heldBackReady = true
        GL.glGenerateMipmap(GL.GL_TEXTURE_2D_ARRAY)
        GlUtil.check("held")
    }

    // Actors

    private fun actor(box: Int): BoxActor? {
        if (box !in baseSlot.indices) return null
        for (a in actors) if (a.box == box) return a
        for (a in actors) if (a.box < 0) return a.also { it.start(box) }
        // All busy: take over the one nearest to being home.
        var best = actors[0]
        for (a in actors) if (a.held + a.lift < best.held + best.lift) best = a
        best.start(box)
        return best
    }

    private fun stepActors(dt: Float, back: Boolean): Boolean {
        for (a in actors) {
            a.wantLift = false
            a.wantHeld = false
        }
        if (highlight >= 0) actor(highlight)?.wantLift = true
        if (held >= 0) actor(held)?.let {
            it.wantHeld = true
            it.wantBack = back
        }
        var moving = false
        for (a in actors) {
            if (a.box < 0) continue
            val before = a.held
            if (a.step(if (still) BoxActor.AT_ONCE else dt)) moving = true
            if (a.wantHeld && before < 1f && a.held == 1f) host.onHeldSettled(a.box)
            if (a.idle) a.box = -1
        }
        return moving
    }

    private fun heldAmount(): Float {
        var most = 0f
        for (a in actors) if (a.box >= 0 && a.held > most) most = a.held
        return BoxActor.smooth(most)
    }

    private fun isActor(box: Int): Boolean {
        for (a in actors) if (a.box == box) return true
        return false
    }

    // Drawing

    private fun draw(b: BakedStore) {
        drawCalls = 0
        triangles = 0
        val ease = BoxActor.smooth(fade)
        val dim = ease * (1f - 0.52f * heldAmount())
        GL.glClearColor(0.035f, 0.024f, 0.045f, 1f)
        GL.glDepthMask(true)
        GL.glClear(GL.GL_COLOR_BUFFER_BIT or GL.GL_DEPTH_BUFFER_BIT)
        Mat4.perspective(projection, pose.fov, aspect, NEAR, FAR)
        Mat4.view(view, pose.x, pose.y, pose.z, pose.yaw, pose.pitch)
        Mat4.multiply(vp, projection, view)
        b.culler.cull(vp, pose.x, pose.y, pose.z)

        GL.glActiveTexture(GL.GL_TEXTURE0 + Program.MATERIAL)
        GL.glBindTexture(GL.GL_TEXTURE_2D_ARRAY, materialTexture)
        GL.glActiveTexture(GL.GL_TEXTURE0 + Program.LIGHT)
        GL.glBindTexture(GL.GL_TEXTURE_2D, lightTexture)
        GL.glActiveTexture(GL.GL_TEXTURE0 + Program.ART)

        cases(b, dim)
        for (a in actors) if (a.box >= 0 && a.held == 0f) actorCase(b, a, dim)

        // Woodwork, nearest bays first, then the shell behind everything.
        val ps = programStatic!!
        use(ps, dim)
        GL.glBindVertexArray(staticArray)
        val c = b.culler
        for (k in 0 until c.visibleCount) {
            val g = c.visible[k]
            if (b.groupCount[g] > 0) elements(b.groupCount[g], b.groupStart[g])
        }
        elements(b.shellCount, b.shellStart)

        use(programFloor, dim)
        val r = b.scene.room
        GL.glUniform4f(programFloor.room, r.minX, r.minZ, r.maxX - r.minX, r.maxZ - r.minZ)
        GL.glBindVertexArray(floorArray)
        GL.glDrawArrays(GL.GL_TRIANGLE_STRIP, 0, 4)
        drawCalls++
        triangles += 2

        if (b.signCount > 0) {
            use(programSign, dim)
            GL.glBindTexture(GL.GL_TEXTURE_2D_ARRAY, signTexture)
            GL.glBindVertexArray(signArray)
            quadElements(b.signCount)
        }
        if (b.backdropCount > 0) {
            use(programStreet, dim)
            GL.glBindTexture(GL.GL_TEXTURE_2D, streetTexture)
            GL.glBindVertexArray(streetArray)
            quadElements(b.backdropCount)
        }

        // Light added on top.
        GL.glEnable(GL.GL_BLEND)
        GL.glBlendFunc(GL.GL_ONE, GL.GL_ONE)
        GL.glDepthMask(false)
        if (b.glassCount > 0) {
            use(programGlass, dim)
            GL.glBindVertexArray(glassArray)
            quadElements(b.glassCount)
        }
        use(programGlow, dim)
        if (b.haloCount > 0) {
            GL.glBindVertexArray(haloArray)
            quadElements(b.haloCount)
        }
        for (a in actors) if (a.box >= 0 && a.lift > 0f && a.held == 0f) glow(b, a)
        GL.glDisable(GL.GL_BLEND)
        GL.glDepthMask(true)

        // In the hand: over everything. A case is convex, so culling orders it.
        var any = false
        for (a in actors) if (a.box >= 0 && a.held > 0f) {
            if (!any) GL.glDisable(GL.GL_DEPTH_TEST)
            any = true
            actorCase(b, a, ease)
        }
        if (any) GL.glEnable(GL.GL_DEPTH_TEST)
        GL.glBindVertexArray(0)
        frameDraws = drawCalls
        frameTriangles = triangles
        textureBytes = basePages.bytes + detailPages.bytes + sceneBytes +
            if (heldTexture != 0) HELD.width * HELD.height * 4 * 2 * 4 / 3 else 0
    }

    private fun use(p: Program, dim: Float) {
        GL.glUseProgram(p.id)
        GL.glUniformMatrix4fv(p.vp, 1, false, vp, 0)
        if (p.dim >= 0) GL.glUniform1f(p.dim, dim)
        if (p.eye >= 0) GL.glUniform3f(p.eye, pose.x, pose.y, pose.z)
        if (p.plastic >= 0) GL.glUniform3f(p.plastic, 0.085f, 0.078f, 0.09f)
    }

    private fun elements(count: Int, start: Int) {
        GL.glDrawElements(GL.GL_TRIANGLES, count, GL.GL_UNSIGNED_INT, start * 4)
        drawCalls++
        triangles += count / 3
    }

    private fun quadElements(count: Int) {
        GL.glDrawElements(GL.GL_TRIANGLES, count * 6, GL.GL_UNSIGNED_SHORT, 0)
        drawCalls++
        triangles += count * 2
    }

    /** Gathers the visible cases into one buffer, grouped by texture page, and draws each group. */
    private fun cases(b: BakedStore, dim: Float) {
        val c = b.culler
        val dPages = detailPages.count
        val bPages = basePages.count
        val flatKey = dPages + bPages * 2
        java.util.Arrays.fill(keyCount, 0)
        var n = 0
        for (k in 0 until c.visibleCount) {
            val g = c.visible[k]
            if (!c.drawsBoxes(g)) continue
            val nearBay = c.distanceTo(g) < NEAR_CASES
            for (i in b.boxStart[g] until b.boxStart[g + 1]) {
                val box = b.boxOrder[i]
                if (isActor(box)) continue
                val ds = detailSlot[box]
                val bs = baseSlot[box]
                val key = when {
                    ds >= 0 && c.distanceTo(g) < DETAIL_CASES -> detailPages.page(ds)
                    bs >= 0 -> dPages + basePages.page(bs) + if (nearBay) 0 else bPages
                    else -> flatKey
                }
                drawList[n] = box
                drawKey[n] = key
                keyCount[key]++
                n++
            }
        }
        drawnBoxes = n
        if (n == 0) return
        var at = 0
        for (k in keyCount.indices) {
            keyStart[k] = at
            at += keyCount[k]
        }
        val f = BakedStore.BOX_FLOATS
        val data = b.boxData
        for (i in 0 until n) {
            val box = drawList[i]
            val key = drawKey[i]
            val o = keyStart[key]++ * f
            val s = box * f
            System.arraycopy(data, s, stream, o, f)
            val lean = data[s + 6] * 0.6f
            if (key == flatKey) {
                stream[o + 6] = lean
                stream[o + 8] *= flatColor[box * 3]
                stream[o + 9] *= flatColor[box * 3 + 1]
                stream[o + 10] *= flatColor[box * 3 + 2]
            } else {
                stream[o + 6] = lean + if (key < dPages) detailPages.layer(detailSlot[box]) else basePages.layer(baseSlot[box])
            }
        }
        ring = (ring + 1) % RING
        streamBuffer.clear()
        streamBuffer.put(stream, 0, n * f)
        streamBuffer.flip()
        GL.glBindBuffer(GL.GL_ARRAY_BUFFER, instanceBuffers[ring])
        GL.glBufferSubData(GL.GL_ARRAY_BUFFER, 0, n * f * 4, streamBuffer)

        for (key in keyCount.indices) {
            val count = keyCount[key]
            if (count == 0) continue
            val first = keyStart[key] - count
            val isFar = key >= dPages + bPages && key != flatKey
            val program = if (key == flatKey) programFlat else if (isFar) programFar else programNear
            use(program, dim)
            if (key < dPages) GL.glBindTexture(GL.GL_TEXTURE_2D_ARRAY, detailPages.id(key))
            else if (key != flatKey) GL.glBindTexture(GL.GL_TEXTURE_2D_ARRAY, basePages.id((key - dPages) % bPages))
            val farMesh = isFar || key == flatKey
            GL.glBindVertexArray(if (farMesh) farArrays[ring] else nearArrays[ring])
            GL.glBindBuffer(GL.GL_ARRAY_BUFFER, instanceBuffers[ring])
            val stride = f * 4
            GL.glVertexAttribPointer(2, 4, GL.GL_FLOAT, false, stride, first * stride)
            GL.glVertexAttribPointer(3, 4, GL.GL_FLOAT, false, stride, first * stride + 16)
            GL.glVertexAttribPointer(4, 4, GL.GL_FLOAT, false, stride, first * stride + 32)
            val m = if (farMesh) far else near
            GL.glDrawElementsInstanced(GL.GL_TRIANGLES, m.mainCount, GL.GL_UNSIGNED_SHORT, 0, count)
            drawCalls++
            triangles += m.mainCount / 3 * count
        }
    }

    private fun actorCase(b: BakedStore, a: BoxActor, dim: Float) {
        val o = a.box * BakedStore.BOX_FLOATS
        val d = b.boxData
        a.place(d, o, pose, aspect, shift, fill)
        Mat4.box(model, a.x, a.y, a.z, a.yaw, a.lean, d[o + 3] * a.scale, d[o + 7] * a.scale, d[o + 11] * a.scale)
        val hand = BoxActor.smooth(a.held)
        val lift = 1f + 0.16f * a.lift * (1f - hand)
        val ds = detailSlot[a.box]
        val bs = baseSlot[a.box]
        val ownArt = heldTextureBox == a.box && heldFrontReady
        val hasArt = ownArt || ds >= 0 || bs >= 0
        val program = if (hasArt) programActor else programActorFlat
        use(program, dim)
        // Towards a neutral, fully lit case as it comes to the hand.
        fun tint(k: Int): Float {
            val shelf = d[o + 8 + k] * lift
            return (shelf + (1.06f - shelf) * hand) * dim * if (hasArt) 1f else flatColor[a.box * 3 + k]
        }
        GL.glUniform3f(program.tint, tint(0), tint(1), tint(2))
        GL.glUniformMatrix4fv(program.model, 1, false, model, 0)
        if (a.lift > 0f && a.held < 0.5f) {
            // The rim warms up.
            val k = a.lift * (1f - hand)
            GL.glUniform3f(program.plastic, 0.085f + 0.9f * k, 0.078f + 0.62f * k, 0.09f + 0.22f * k)
        }
        GL.glBindVertexArray(actorArray)
        when {
            ownArt -> {
                GL.glBindTexture(GL.GL_TEXTURE_2D_ARRAY, heldTexture)
                GL.glUniform1f(program.layer, 0f)
            }
            ds >= 0 -> {
                GL.glBindTexture(GL.GL_TEXTURE_2D_ARRAY, detailPages.id(detailPages.page(ds)))
                GL.glUniform1f(program.layer, detailPages.layer(ds).toFloat())
            }
            bs >= 0 -> {
                GL.glBindTexture(GL.GL_TEXTURE_2D_ARRAY, basePages.id(basePages.page(bs)))
                GL.glUniform1f(program.layer, basePages.layer(bs).toFloat())
            }
        }
        GL.glDrawElements(GL.GL_TRIANGLES, near.mainCount, GL.GL_UNSIGNED_SHORT, 0)
        drawCalls++
        if (a.turned > 0f) {
            if (heldTextureBox == a.box && heldBackReady) {
                use(programActor, dim)
                GL.glUniform3f(programActor.tint, 1.04f * dim, 1.04f * dim, 1.04f * dim)
                GL.glUniformMatrix4fv(programActor.model, 1, false, model, 0)
                GL.glBindTexture(GL.GL_TEXTURE_2D_ARRAY, heldTexture)
                GL.glUniform1f(programActor.layer, 1f)
            }
            GL.glDrawElements(GL.GL_TRIANGLES, near.backCount, GL.GL_UNSIGNED_SHORT, near.backStart * 2)
            drawCalls++
        }
    }

    /** The warm bloom around a highlighted case. */
    private fun glow(b: BakedStore, a: BoxActor) {
        val o = a.box * BakedStore.BOX_FLOATS
        val d = b.boxData
        val c = d[o + 4]; val s = d[o + 5]
        val w = d[o + 3] / 2 + 0.15f; val h = d[o + 7] / 2 + 0.15f
        // Behind the case's own back, so it lights what is around it.
        val out = -d[o + 11] / 2 + 0.004f + 0.02f * a.lift
        val g = b.scene.palette.glow
        val k = 0.85f * a.lift
        for (i in 0..3) {
            val u = if (i == 1 || i == 3) 1f else -1f
            val v = if (i >= 2) 1f else -1f
            val q = i * BakedStore.HALO_FLOATS
            glowFloats[q] = a.x + c * w * u + s * out
            glowFloats[q + 1] = a.y + h * v
            glowFloats[q + 2] = a.z - s * w * u + c * out
            glowFloats[q + 3] = u
            glowFloats[q + 4] = v
            glowFloats[q + 5] = ((g shr 16) and 255) / 255f * k
            glowFloats[q + 6] = ((g shr 8) and 255) / 255f * k
            glowFloats[q + 7] = (g and 255) / 255f * k
        }
        glowData.clear()
        glowData.put(glowFloats)
        glowData.flip()
        GL.glBindVertexArray(glowArray)
        GL.glBindBuffer(GL.GL_ARRAY_BUFFER, glowBuffer)
        GL.glBufferSubData(GL.GL_ARRAY_BUFFER, 0, glowFloats.size * 4, glowData)
        GL.glDrawArrays(GL.GL_TRIANGLE_STRIP, 0, 4)
        drawCalls++
    }

    companion object {
        const val NEAR = 0.06f
        const val FAR = 60f
        const val RING = 4
        const val NEAR_CASES = 6.5f
        const val DETAIL_CASES = 5f
        val HELD = JacketSize(576, 768, 64)
        private val QUAD = intArrayOf(0, 1, 2, 0, 2, 3)
    }
}

/** Recent frame times, written by the GL thread and drained by anyone. */
internal class FrameTimes {
    private val gaps = LongArray(8192)
    private val cpu = LongArray(8192)
    private var n = 0

    @Synchronized
    fun add(gap: Long, cpuNanos: Long) {
        if (n == gaps.size) return
        gaps[n] = gap; cpu[n] = cpuNanos
        n++
    }

    @Synchronized
    fun drain(): StoreFrames {
        val out = StoreFrames(gaps.copyOf(n), cpu.copyOf(n))
        n = 0
        return out
    }
}
