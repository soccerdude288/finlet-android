package app.finlet.store3d

import android.opengl.GLES30 as GL
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

internal const val TAG = "Store3d"

/** A linked program. Uniform locations are looked up once. */
internal class Program(vertex: String, fragment: String) {
    val id: Int
    val vp: Int
    val dim: Int
    val eye: Int
    val plastic: Int
    val model: Int
    val tint: Int
    val layer: Int
    val room: Int

    init {
        val v = compile(GL.GL_VERTEX_SHADER, vertex)
        val f = compile(GL.GL_FRAGMENT_SHADER, fragment)
        id = GL.glCreateProgram()
        GL.glAttachShader(id, v)
        GL.glAttachShader(id, f)
        GL.glLinkProgram(id)
        val ok = IntArray(1)
        GL.glGetProgramiv(id, GL.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw IllegalStateException("link: " + GL.glGetProgramInfoLog(id))
        GL.glDeleteShader(v)
        GL.glDeleteShader(f)
        vp = GL.glGetUniformLocation(id, "uVp")
        dim = GL.glGetUniformLocation(id, "uDim")
        eye = GL.glGetUniformLocation(id, "uEye")
        plastic = GL.glGetUniformLocation(id, "uPlastic")
        model = GL.glGetUniformLocation(id, "uModel")
        tint = GL.glGetUniformLocation(id, "uTint")
        layer = GL.glGetUniformLocation(id, "uLayer")
        room = GL.glGetUniformLocation(id, "uRoom")
        GL.glUseProgram(id)
        for ((name, unit) in UNITS) {
            val at = GL.glGetUniformLocation(id, name)
            if (at >= 0) GL.glUniform1i(at, unit)
        }
    }

    private fun compile(type: Int, source: String): Int {
        val s = GL.glCreateShader(type)
        GL.glShaderSource(s, source)
        GL.glCompileShader(s)
        val ok = IntArray(1)
        GL.glGetShaderiv(s, GL.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) throw IllegalStateException("compile: " + GL.glGetShaderInfoLog(s))
        return s
    }

    companion object {
        // The material array stays bound to unit 0 and the light map to 1 for a whole frame.
        const val MATERIAL = 0
        const val LIGHT = 1
        const val ART = 2
        private val UNITS = arrayOf("uMaterial" to MATERIAL, "uLight" to LIGHT, "uArt" to ART)
    }
}

internal object GlUtil {
    fun buffer(target: Int, data: ByteBuffer): Int {
        val id = IntArray(1)
        GL.glGenBuffers(1, id, 0)
        GL.glBindBuffer(target, id[0])
        GL.glBufferData(target, data.remaining(), data, GL.GL_STATIC_DRAW)
        return id[0]
    }

    fun floats(data: FloatArray): ByteBuffer {
        val b = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder())
        b.asFloatBuffer().put(data)
        return b
    }

    fun floatBuffer(n: Int): FloatBuffer =
        ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    fun vertexArray(): Int {
        val id = IntArray(1)
        GL.glGenVertexArrays(1, id, 0)
        GL.glBindVertexArray(id[0])
        return id[0]
    }

    fun attribute(index: Int, size: Int, type: Int, normalized: Boolean, stride: Int, offset: Int) {
        GL.glEnableVertexAttribArray(index)
        GL.glVertexAttribPointer(index, size, type, normalized, stride, offset)
    }

    fun texture(target: Int, unit: Int, min: Int, wrap: Int): Int {
        val id = IntArray(1)
        GL.glGenTextures(1, id, 0)
        GL.glActiveTexture(GL.GL_TEXTURE0 + unit)
        GL.glBindTexture(target, id[0])
        GL.glTexParameteri(target, GL.GL_TEXTURE_MIN_FILTER, min)
        GL.glTexParameteri(target, GL.GL_TEXTURE_MAG_FILTER, GL.GL_LINEAR)
        GL.glTexParameteri(target, GL.GL_TEXTURE_WRAP_S, wrap)
        GL.glTexParameteri(target, GL.GL_TEXTURE_WRAP_T, wrap)
        return id[0]
    }

    /**
     * False where ETC texture arrays don't work: the Android emulator's software
     * GL takes the blocks without an error and samples black. There they are
     * unpacked to RGBA instead, at eight times the memory. Set by [probeEtc] for
     * each new context.
     */
    private var etc = true
    private var unpacked: ByteBuffer? = null

    fun probeEtc() {
        val renderer = GL.glGetString(GL.GL_RENDERER) ?: ""
        etc = !renderer.contains("SwiftShader") && !renderer.contains("Emulator")
        check("context")
        val id = texture(GL.GL_TEXTURE_2D_ARRAY, Program.ART, GL.GL_LINEAR, GL.GL_CLAMP_TO_EDGE)
        storage(2, 8, 8, 2)
        etcLayer(1, 8, 8, 2, ByteBuffer.allocateDirect(40))
        if (GL.glGetError() != GL.GL_NO_ERROR) etc = false
        if (!etc) Log.w(TAG, "no ETC texture arrays on $renderer; unpacking covers")
        GL.glDeleteTextures(1, intArrayOf(id), 0)
    }

    /** Immutable storage for ETC layers in the bound array. */
    fun storage(levels: Int, width: Int, height: Int, layers: Int) {
        val format = if (etc) GL.GL_COMPRESSED_RGB8_ETC2 else GL.GL_RGBA8
        GL.glTexStorage3D(GL.GL_TEXTURE_2D_ARRAY, levels, format, width, height, layers)
        // Immutable storage implies this; not every driver knows.
        GL.glTexParameteri(GL.GL_TEXTURE_2D_ARRAY, GL.GL_TEXTURE_MAX_LEVEL, levels - 1)
    }

    /** Uploads a mip chain of ETC blocks to one layer of the bound array. */
    fun etcLayer(layer: Int, width: Int, height: Int, levels: Int, data: ByteBuffer) {
        var at = data.position()
        for (l in 0 until levels) {
            val w = maxOf(1, width shr l); val h = maxOf(1, height shr l)
            val bytes = Etc1.sizeOf(w, h)
            if (etc) {
                data.limit(at + bytes)
                data.position(at)
                GL.glCompressedTexSubImage3D(
                    GL.GL_TEXTURE_2D_ARRAY, l, 0, 0, layer, w, h, 1, GL.GL_COMPRESSED_RGB8_ETC2, bytes, data,
                )
            } else {
                val room = unpacked?.takeIf { it.capacity() >= w * h * 4 }
                    ?: ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder()).also { unpacked = it }
                Etc1.decode(data, at, w, h, room.asIntBuffer())
                room.clear()
                GL.glTexSubImage3D(
                    GL.GL_TEXTURE_2D_ARRAY, l, 0, 0, layer, w, h, 1, GL.GL_RGBA, GL.GL_UNSIGNED_BYTE, room,
                )
            }
            at += bytes
        }
    }

    /** Logs what GL has to say. Throws when it has run out of memory: nothing drawn after that can be trusted. */
    fun check(where: String) {
        var full = false
        var left = 16
        var e = GL.glGetError()
        while (e != GL.GL_NO_ERROR && left-- > 0) {
            Log.w(TAG, "GL error 0x${Integer.toHexString(e)} at $where")
            if (e == GL.GL_OUT_OF_MEMORY) full = true
            e = GL.glGetError()
        }
        if (full) throw GlOutOfMemory(where)
    }
}

/** Pages of ETC texture array, made as slots are first filled. GL thread only. */
internal class ArtPages(private val size: JacketSize, slots: Int, private val perPage: Int) {
    val count: Int = if (perPage == 0) 0 else (slots + perPage - 1) / perPage
    private val lastLayers = if (count == 0) 0 else slots - (count - 1) * perPage
    private val ids = IntArray(count)
    var bytes: Int = 0
        private set

    fun page(slot: Int): Int = slot / perPage

    fun layer(slot: Int): Int = slot % perPage

    fun id(page: Int): Int = ids[page]

    fun forget() {
        ids.fill(0)
        bytes = 0
    }

    fun upload(slot: Int, data: ByteBuffer) {
        val p = page(slot)
        if (ids[p] == 0) {
            val layers = if (p == count - 1) lastLayers else perPage
            ids[p] = GlUtil.texture(
                GL.GL_TEXTURE_2D_ARRAY, Program.ART, GL.GL_LINEAR_MIPMAP_NEAREST, GL.GL_CLAMP_TO_EDGE,
            )
            GlUtil.storage(size.levels, size.width, size.height, layers)
            GlUtil.check("covers")
            bytes += layers * TextureBudget.bytes(size)
        } else {
            GL.glActiveTexture(GL.GL_TEXTURE0 + Program.ART)
            GL.glBindTexture(GL.GL_TEXTURE_2D_ARRAY, ids[p])
        }
        GlUtil.etcLayer(layer(slot), size.width, size.height, size.levels, data)
    }

    fun delete() {
        GL.glDeleteTextures(count, ids, 0)
        forget()
    }
}
