package app.finlet.store3d

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future

/** Everything a scene needs on the GPU, built by worker threads. */
internal class PreparedStore(
    val baked: BakedStore,
    val materials: Array<ByteBuffer>,
    val signs: Array<ByteBuffer>,
    val street: ByteBuffer?,
    val prepareMillis: Long,
) {
    companion object {
        /** The surfaces don't depend on the scene; a second visit reuses them (about 260 KB). */
        private val cache = arrayOfNulls<ByteBuffer>(Materials.COUNT)

        fun chain(pixels: IntArray, width: Int, height: Int): ByteBuffer {
            var bytes = 0
            val levels = levels(width, height)
            for (l in 0 until levels) bytes += Etc1.sizeOf(maxOf(1, width shr l), maxOf(1, height shr l))
            val out = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
            ArtPipeline.encodeChain(pixels, width, height, levels, out, IntArray(width * height), Etc1.Work())
            out.flip()
            return out
        }

        fun levels(width: Int, height: Int): Int {
            var n = 1
            while (maxOf(width, height) shr n > 0) n++
            return n
        }

        /** null when cancelled. Call off the main thread; [pool] must have room for other work. */
        fun prepare(scene: StoreScene, pool: ExecutorService, cancelled: () -> Boolean): PreparedStore? {
            val start = System.nanoTime()
            val surfaces: List<Future<ByteBuffer>> = List(Materials.COUNT) { layer ->
                pool.submit(Callable {
                    synchronized(cache) { cache[layer] } ?: chain(
                        Materials.draw(layer), Materials.SIZE, Materials.SIZE,
                    ).also { made -> synchronized(cache) { cache[layer] = made } }
                })
            }
            val hasStreet = scene.fixtures.any { it.kind == FixtureKind.DOORWAY || it.kind == FixtureKind.WINDOW }
            val street = if (hasStreet) pool.submit(Callable {
                val picture = Street.draw()
                val b = ByteBuffer.allocateDirect(picture.byteCount).order(ByteOrder.nativeOrder())
                picture.copyPixelsToBuffer(b)
                picture.recycle()
                b.flip()
                b as ByteBuffer
            }) else null
            val signs = StoreBaker.signFaces(scene).first.map { i ->
                pool.submit(Callable { chain(SignPainter.draw(scene.signs[i]), SignPainter.WIDTH, SignPainter.HEIGHT) })
            }
            val baked = StoreBaker(scene, cancelled).bake(pool) ?: return null
            val out = PreparedStore(
                baked,
                Array(Materials.COUNT) { surfaces[it].get().duplicate() },
                Array(signs.size) { signs[it].get() },
                street?.get(),
                (System.nanoTime() - start) / 1_000_000,
            )
            return if (cancelled()) null else out
        }
    }
}
