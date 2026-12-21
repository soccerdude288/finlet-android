package app.finlet.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Port of MovieTimeTests/VideoMediaInfoTests.swift.

class VideoMediaInfoTest {

    @Test
    fun `primary container collapses ffmpeg probe list`() {
        // Jellyfin PlaybackInfo reports the demuxer list, not a clean container.
        assertEquals("mp4", VideoMediaInfo.primaryContainer("mov,mp4,m4a,3gp,3g2,mj2"))
        assertEquals("webm", VideoMediaInfo.primaryContainer("matroska,webm"))
        assertEquals("mkv", VideoMediaInfo.primaryContainer("mkv"))
        assertEquals("avi", VideoMediaInfo.primaryContainer("avi"))
        assertNull(VideoMediaInfo.primaryContainer(null))
        assertNull(VideoMediaInfo.primaryContainer(""))
    }

    @Test
    fun `file type and chips formatting`() {
        val info = VideoMediaInfo(
            container = "mov,mp4,m4a,3gp,3g2,mj2",
            sizeBytes = 1_306_837_993L,
            width = 1920,
            height = 1080,
            videoCodec = "h264",
            audioCodec = "aac",
            audioChannels = 6,
        )
        assertEquals("MP4", info.fileTypeText)
        assertEquals("1080p", info.resolutionText)
        assertEquals("H.264", info.videoCodecText)
        assertEquals("AAC 5.1", info.audioText)
        assertEquals("MP4", info.chips.first())
        assertTrue(info.chips.contains("1080p"))
        assertTrue(info.chips.contains("AAC 5.1"))
        // Byte formatting is locale-sensitive; pin the unit, not the digits.
        assertTrue(info.sizeText!!.endsWith(" GB"))
    }

    @Test
    fun `resolution buckets`() {
        assertEquals("4K", VideoMediaInfo(height = 2160).resolutionText)
        assertEquals("1440p", VideoMediaInfo(height = 1440).resolutionText)
        assertEquals("1080p", VideoMediaInfo(height = 1080).resolutionText)
        assertEquals("720p", VideoMediaInfo(height = 720).resolutionText)
        assertEquals("576p", VideoMediaInfo(height = 576).resolutionText)
        assertEquals("480p", VideoMediaInfo(height = 480).resolutionText)
        assertNull(VideoMediaInfo(height = null).resolutionText)
        assertNull(VideoMediaInfo(height = 0).resolutionText)
    }

    @Test
    fun `audio layouts`() {
        assertEquals("Dolby+ 7.1", VideoMediaInfo(audioCodec = "eac3", audioChannels = 8).audioText)
        assertEquals("AAC Stereo", VideoMediaInfo(audioCodec = "aac", audioChannels = 2).audioText)
        assertEquals("AAC", VideoMediaInfo(audioCodec = "aac", audioChannels = null).audioText)
    }

    @Test
    fun `empty info has no chips`() {
        assertTrue(VideoMediaInfo().chips.isEmpty())
    }

    @Test
    fun `byte format uses decimal units and trims trailing zeros`() {
        assertEquals("0 bytes", ByteFormat.string(0))
        assertEquals("1 byte", ByteFormat.string(1))
        assertEquals("412 bytes", ByteFormat.string(412))
        // KB: no decimals; MB: one; GB: up to two — trailing zeros trimmed.
        assertEquals("412 KB", ByteFormat.string(412_000))
        assertTrue(ByteFormat.string(412_000_000).endsWith(" MB"))
        assertTrue(ByteFormat.string(2_300_000_000L).endsWith(" GB"))
        // Whole values don't carry a dangling separator.
        assertEquals("2 GB", ByteFormat.string(2_000_000_000L))
    }
}
