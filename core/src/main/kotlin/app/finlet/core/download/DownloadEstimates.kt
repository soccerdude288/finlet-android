package app.finlet.core.download

import app.finlet.core.jellyfin.JellyfinTicks

/** Size arithmetic for saves (AppStore's `transcodeEstimate` and its friends). */
object DownloadEstimates {

    internal fun bytes(bitrate: Int, runtimeTicks: Long): Long =
        (bitrate / 8.0 * JellyfinTicks.seconds(runtimeTicks)).toLong()

    /**
     * Bitrate x runtime, capped at the source: the ceiling is one the server
     * stays under, and transcoding never adds detail.
     */
    fun transcode(maxBitrate: Int, seconds: Double, sourceSize: Long?): Long {
        val projected = (maxBitrate / 8.0 * seconds).toLong()
        return if (sourceSize != null && sourceSize > 0) minOf(projected, sourceSize) else projected
    }

    /** Rough size of a save; null when it can't be known. */
    fun estimate(runtimeTicks: Long?, quality: DownloadQuality, sourceSize: Long?): Long? {
        if (quality.isOriginal) return sourceSize?.takeIf { it > 0 }
        if (runtimeTicks == null || runtimeTicks <= 0) return null
        return transcode(quality.estimatedBitrate, JellyfinTicks.seconds(runtimeTicks), sourceSize)
    }

    /**
     * The tiers worth offering: one that cannot shrink the source is Original
     * under another name. With nothing to compare, everything is offered.
     */
    fun offeredQualities(runtimeTicks: Long?, sourceSize: Long?): List<DownloadQuality> =
        DownloadQuality.entries.filter { it.isOriginal || it.shrinks(runtimeTicks, sourceSize) != false }

    /** Why a menu has a single row; null when there is a real choice. */
    fun onlyOriginalNote(offered: List<DownloadQuality>): String? =
        if (offered == listOf(DownloadQuality.ORIGINAL)) {
            "Already a small file, so there's no smaller copy to make."
        } else {
            null
        }
}

/**
 * What this TV may still save. Both test TVs have about 4 GB free or less and
 * Android starts shedding caches and misbehaving when storage runs out, so a
 * save must leave [RESERVE_BYTES] alone.
 */
object StorageBudget {
    /** Android's own low-storage mark is at most 500 MB; stay above it. */
    const val RESERVE_BYTES = 600L * 1024 * 1024

    /** Room for a new save of [bytes] with [committed] already promised to others. */
    fun fits(bytes: Long, freeBytes: Long?, committed: Long = 0): Boolean {
        if (freeBytes == null) return true
        return bytes <= (freeBytes - RESERVE_BYTES - committed).coerceAtLeast(0)
    }

    /** Still room to keep writing. */
    fun mayWrite(freeBytes: Long?): Boolean = freeBytes == null || freeBytes >= RESERVE_BYTES

    /** What a record still has to write, as far as anyone knows. */
    fun remaining(record: DownloadRecord): Long {
        if (record.phase == DownloadPhase.DONE || record.phase == DownloadPhase.FAILED) return 0
        val total = record.totalBytes ?: record.estimatedBytes ?: return 0
        return (total - record.bytesWritten).coerceAtLeast(0)
    }
}
