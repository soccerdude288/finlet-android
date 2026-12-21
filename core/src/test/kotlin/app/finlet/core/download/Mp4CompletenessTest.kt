package app.finlet.core.download

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The shape ffmpeg gives a transcode: header, fragments, index. */
internal object Mp4Fixture {
    fun box(type: String, vararg parts: ByteArray): ByteArray {
        val body = parts.fold(ByteArray(0)) { all, part -> all + part }
        return bytes { writeInt(body.size + 8); writeBytes(type); write(body) }
    }

    fun bytes(write: DataOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().also { DataOutputStream(it).write() }.toByteArray()

    private const val SCALE = 1000

    private val moov = box(
        "moov",
        box(
            "trak",
            box("tkhd", bytes { writeInt(0); writeInt(0); writeInt(0); writeInt(1); writeInt(0) }),
            box("mdia", box("mdhd", bytes { writeInt(0); writeInt(0); writeInt(0); writeInt(SCALE); writeInt(0) })),
        ),
    )

    /** Version 1 entries of 19 bytes, as Jellyfin 12.4's ffmpeg writes them. */
    fun index(seconds: Int): ByteArray {
        val tfra = box(
            "tfra",
            bytes {
                writeInt(0x01000000); writeInt(1); writeInt(0); writeInt(2)
                for (time in listOf(0, seconds)) {
                    writeLong(time.toLong() * SCALE); writeLong(0); writeByte(1); writeByte(1); writeByte(1)
                }
            },
        )
        return box("mfra", tfra, box("mfro", bytes { writeInt(0); writeInt(tfra.size + 24) }))
    }

    fun fragmented(seconds: Int, index: ByteArray = index(seconds)): ByteArray =
        box("ftyp", ByteArray(4)) + moov + box("moof", ByteArray(40)) + box("mdat", ByteArray(400)) + index
}

class Mp4CompletenessTest {
    @get:Rule val temp = TemporaryFolder()

    private fun complete(bytes: ByteArray, runtime: Double? = 100.0): Boolean =
        Mp4Completeness.isComplete(File(temp.root, "v.mp4").apply { writeBytes(bytes) }, runtime)

    @Test fun aWholeTranscodePasses() = assertTrue(complete(Mp4Fixture.fragmented(100)))

    @Test fun aTranscodeWithoutItsIndexWasCutShort() =
        assertFalse(complete(Mp4Fixture.fragmented(100, index = ByteArray(0))))

    @Test fun aFileCutAnywhereInsideABoxFails() {
        val whole = Mp4Fixture.fragmented(100)
        for (length in listOf(0, 5, 50, 200, whole.size - 1)) assertFalse("$length", complete(whole.copyOf(length)))
    }

    /** ffmpeg told to stop finishes the file properly, halfway through the film. */
    @Test fun aTidyFileThatEndsTooEarlyFails() {
        assertFalse(complete(Mp4Fixture.fragmented(3000), runtime = 7200.0))
        assertTrue(complete(Mp4Fixture.fragmented(7130), runtime = 7200.0))
        assertFalse("a hundred seconds is not slack", complete(Mp4Fixture.fragmented(7100), runtime = 7200.0))
        assertTrue("a short clip's last keyframe", complete(Mp4Fixture.fragmented(180), runtime = 215.0))
        assertTrue("no runtime to compare with", complete(Mp4Fixture.fragmented(5), runtime = null))
    }

    @Test fun anOrdinaryMp4Passes() {
        val plain = Mp4Fixture.box("ftyp", ByteArray(4)) + Mp4Fixture.box("mdat", ByteArray(20)) + Mp4Fixture.box("moov", ByteArray(20))
        assertTrue(complete(plain))
        assertFalse(complete(Mp4Fixture.box("ftyp", ByteArray(4)) + Mp4Fixture.box("mdat", ByteArray(20))))
    }

    private fun plain(seconds: Int, long: Boolean = false): ByteArray {
        val times = Mp4Fixture.bytes {
            writeInt(if (long) 0x01000000 else 0)
            if (long) { writeLong(0); writeLong(0) } else { writeInt(0); writeInt(0) }
            writeInt(600)
            if (long) writeLong(seconds * 600L) else writeInt(seconds * 600)
        }
        return Mp4Fixture.box("ftyp", ByteArray(4)) + Mp4Fixture.box("mdat", ByteArray(20)) +
            Mp4Fixture.box("moov", Mp4Fixture.box("mvhd", times))
    }

    @Test fun anOrdinaryMp4ThatEndsTooEarlyFails() {
        for (long in listOf(false, true)) {
            assertTrue(complete(plain(7150, long), runtime = 7200.0))
            assertFalse(complete(plain(6490, long), runtime = 7200.0))
            assertTrue("no runtime to compare with", complete(plain(5, long), runtime = null))
        }
    }

    @Test fun somethingElseEntirelyFails() {
        assertFalse(complete("<html>not a video</html>".encodeToByteArray()))
        assertFalse(Mp4Completeness.isComplete(File(temp.root, "absent"), 1.0))
    }
}
