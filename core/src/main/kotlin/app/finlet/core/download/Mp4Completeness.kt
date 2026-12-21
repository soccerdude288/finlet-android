package app.finlet.core.download

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Whether an MP4 the server made on the fly arrived whole. Such a file has no
 * known length, so this reads its structure: every top-level box must fit, and
 * a fragmented file must end with the index ffmpeg writes last (`mfra`), whose
 * last entry must be near the end of the title. The index is also what makes
 * the saved copy seekable. A file that isn't fragmented says in its header how
 * long it is.
 */
object Mp4Completeness {

    /** Last keyframe may lie this far before the end, and runtimes are rounded. Never minutes of film. */
    private const val MIN_SLACK_SECONDS = 60.0
    private const val MAX_SLACK_SECONDS = 90.0
    private const val MAX_INDEX_BYTES = 8L * 1024 * 1024

    fun isComplete(file: File, runtimeSeconds: Double?): Boolean = try {
        RandomAccessFile(file, "r").use { check(it, runtimeSeconds) }
    } catch (_: IOException) {
        false
    }

    private data class Box(val type: String, val start: Long, val header: Int, val size: Long)

    private fun check(file: RandomAccessFile, runtimeSeconds: Double?): Boolean {
        val boxes = boxes(file, 0, file.length()) ?: return false
        val moov = boxes.firstOrNull { it.type == "moov" } ?: return false
        if (boxes.none { it.type == "mdat" }) return false
        val fragmented = boxes.any { it.type == "moof" }
        val index = boxes.last().takeIf { it.type == "mfra" }
        if (fragmented && index == null) return false
        if (runtimeSeconds == null || runtimeSeconds <= 0) return true
        val end = (if (fragmented) lastIndexedSecond(file, moov, index!!) else headerSeconds(file, moov)) ?: return true
        return end >= runtimeSeconds - (runtimeSeconds * 0.1).coerceIn(MIN_SLACK_SECONDS, MAX_SLACK_SECONDS)
    }

    /** What the movie header says; null when it says nothing. */
    private fun headerSeconds(file: RandomAccessFile, moov: Box): Double? {
        val header = children(file, moov).firstOrNull { it.type == "mvhd" } ?: return null
        file.seek(header.start + header.header)
        val long = file.readByte().toInt() == 1
        if (header.size < header.header + (if (long) 32 else 20)) return null
        file.seek(header.start + header.header + if (long) 20 else 12)
        val scale = file.readInt().toLong() and 0xffffffffL
        val duration = if (long) file.readLong() else file.readInt().toLong() and 0xffffffffL
        val unknown = if (long) -1L else 0xffffffffL
        return if (scale <= 0 || duration < 0 || duration == unknown) null else duration.toDouble() / scale
    }

    /** Null when the boxes don't add up to the whole range. */
    private fun boxes(file: RandomAccessFile, from: Long, to: Long): List<Box>? {
        val found = mutableListOf<Box>()
        var at = from
        while (at < to) {
            if (to - at < 8) return null
            file.seek(at)
            var size = file.readInt().toLong() and 0xffffffffL
            val type = ByteArray(4).also(file::readFully).toString(Charsets.ISO_8859_1)
            var header = 8
            when (size) {
                0L -> size = to - at
                1L -> {
                    if (to - at < 16) return null
                    size = file.readLong()
                    header = 16
                }
            }
            if (size < header || size > to - at) return null
            found += Box(type, at, header, size)
            at += size
        }
        return found
    }

    private fun children(file: RandomAccessFile, box: Box): List<Box> =
        boxes(file, box.start + box.header, box.start + box.size).orEmpty()

    /** The latest fragment the index names, in seconds. */
    private fun lastIndexedSecond(file: RandomAccessFile, moov: Box, index: Box): Double? {
        if (index.size > MAX_INDEX_BYTES) return null
        val timescales = HashMap<Int, Long>()
        for (trak in children(file, moov).filter { it.type == "trak" }) {
            val parts = children(file, trak)
            val tkhd = parts.firstOrNull { it.type == "tkhd" } ?: continue
            val mdhd = parts.firstOrNull { it.type == "mdia" }
                ?.let { children(file, it) }?.firstOrNull { it.type == "mdhd" } ?: continue
            file.seek(tkhd.start + tkhd.header)
            val longTimes = file.readByte().toInt() == 1
            file.seek(tkhd.start + tkhd.header + if (longTimes) 20 else 12)
            val id = file.readInt()
            file.seek(mdhd.start + mdhd.header)
            val longMedia = file.readByte().toInt() == 1
            file.seek(mdhd.start + mdhd.header + if (longMedia) 20 else 12)
            timescales[id] = file.readInt().toLong() and 0xffffffffL
        }
        return children(file, index).filter { it.type == "tfra" }.mapNotNull { tfra ->
            file.seek(tfra.start + tfra.header)
            val longEntries = file.readByte().toInt() == 1
            file.seek(tfra.start + tfra.header + 4)
            val scale = timescales[file.readInt()]?.takeIf { it > 0 } ?: return@mapNotNull null
            val lengths = file.readInt()
            val count = file.readInt()
            if (count <= 0) return@mapNotNull null
            val tail = (lengths shr 4 and 3) + 1 + ((lengths shr 2 and 3) + 1) + ((lengths and 3) + 1)
            val entry = (if (longEntries) 16 else 8) + tail
            val last = tfra.start + tfra.header + 16 + (count - 1L) * entry
            if (last + entry > tfra.start + tfra.size) return@mapNotNull null
            file.seek(last)
            val time = if (longEntries) file.readLong() else file.readInt().toLong() and 0xffffffffL
            time.toDouble() / scale
        }.maxOrNull()
    }
}
