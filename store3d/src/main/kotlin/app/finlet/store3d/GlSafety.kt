package app.finlet.store3d

import android.opengl.GLSurfaceView
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLContext
import javax.microedition.khronos.egl.EGLDisplay

/**
 * Nothing may be thrown out of a GL thread: there is nobody above it, and the
 * app would go with it. [report] hears of the first failure only.
 */
internal class GlGuard(private val report: (Throwable) -> Unit) {
    var failed: Boolean = false
        private set

    /** Runs [block] until something has failed. An interrupt still ends the thread, which is how it is asked to go. */
    inline fun run(block: () -> Unit) {
        if (failed) return
        try {
            block()
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Throwable) {
            fail(e)
        }
    }

    fun fail(error: Throwable) {
        if (failed) return
        failed = true
        report(error)
    }

    fun reset() {
        failed = false
    }
}

/** The GPU has no more memory. What GL draws after saying so is anyone's guess. */
internal class GlOutOfMemory(where: String) : IllegalStateException("out of graphics memory at $where")

/** [block], or the end of the GL thread: [failed] hears why. */
internal inline fun <T> quietly(failed: (Throwable) -> Unit, block: () -> T): T = try {
    block()
} catch (e: Throwable) {
    failed(e)
    throw InterruptedException("no GL")
}

/**
 * The two places where GLSurfaceView's own code throws on its thread when the
 * device won't go along. Here the failure is told to [failed], and the thread
 * is ended the one way GLSurfaceView ends quietly: by an interrupt.
 */
internal class QuietEgl(private val samples: Int, private val failed: (Throwable) -> Unit) :
    GLSurfaceView.EGLConfigChooser, GLSurfaceView.EGLContextFactory {

    override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig = quietly(failed) { choose(egl, display) }

    override fun createContext(egl: EGL10, display: EGLDisplay, config: EGLConfig): EGLContext = quietly(failed) {
        val made: EGLContext? = egl.eglCreateContext(display, config, EGL10.EGL_NO_CONTEXT, intArrayOf(CLIENT_VERSION, 3, EGL10.EGL_NONE))
        if (made == null || made == EGL10.EGL_NO_CONTEXT) {
            throw IllegalStateException("no GLES 3 context: EGL 0x${Integer.toHexString(egl.eglGetError())}")
        }
        made
    }

    /** A context that won't go is the driver's to clean up. */
    override fun destroyContext(egl: EGL10, display: EGLDisplay, context: EGLContext) {
        egl.eglDestroyContext(display, context)
    }

    private fun choose(egl: EGL10, display: EGLDisplay): EGLConfig {
        for (s in if (samples > 1) intArrayOf(samples, 2, 0) else intArrayOf(0)) {
            val spec = intArrayOf(
                EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8,
                EGL10.EGL_DEPTH_SIZE, 24, EGL10.EGL_STENCIL_SIZE, 0,
                EGL10.EGL_RENDERABLE_TYPE, 0x40,
                EGL10.EGL_SAMPLE_BUFFERS, if (s > 0) 1 else 0, EGL10.EGL_SAMPLES, s,
                EGL10.EGL_NONE,
            )
            val n = IntArray(1)
            if (!egl.eglChooseConfig(display, spec, null, 0, n) || n[0] == 0) continue
            val all = arrayOfNulls<EGLConfig>(n[0])
            egl.eglChooseConfig(display, spec, all, n[0], n)
            // EGL sorts by more than we care about: take the plainest match.
            return all.filterNotNull().minByOrNull { c ->
                attribute(egl, display, c, EGL10.EGL_ALPHA_SIZE) * 100 +
                    attribute(egl, display, c, EGL10.EGL_SAMPLES) * 10 + attribute(egl, display, c, EGL10.EGL_DEPTH_SIZE)
            } ?: continue
        }
        throw IllegalArgumentException("no GLES 3 surface config")
    }

    private val value = IntArray(1)
    private fun attribute(egl: EGL10, display: EGLDisplay, c: EGLConfig, name: Int): Int {
        egl.eglGetConfigAttrib(display, c, name, value)
        return value[0]
    }

    private companion object {
        const val CLIENT_VERSION = 0x3098
    }
}
