package app.finlet.core.playback

import app.finlet.core.jellyfin.MediaSourceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaVersionsTest {
    private fun source(id: String?, name: String? = null, height: Int? = null, size: Long? = null) = MediaSourceInfo(
        id = id, name = name, container = "mp4", size = size,
        mediaStreams = height?.let { listOf(MediaSourceInfo.MediaStream(type = "Video", height = it)) },
    )

    @Test fun selectFindsTheNamedSourceElseTheFirst() {
        val sources = listOf(source("a"), source("b"))
        assertEquals("b", MediaVersions.select(sources, "b")?.id)
        assertEquals("a", MediaVersions.select(sources, null)?.id)
        assertEquals("the file was removed since", "a", MediaVersions.select(sources, "gone")?.id)
        assertNull(MediaVersions.select(emptyList(), "a"))
    }

    @Test fun oneVersionIsNotAChoice() {
        assertTrue(MediaVersions.offered(listOf(source("a", "2D"))).isEmpty())
        assertTrue(MediaVersions.offered(emptyList()).isEmpty())
        assertTrue("a source without an id can't be requested",
            MediaVersions.offered(listOf(source("a", "2D"), source(null, "3D"))).isEmpty())
    }

    @Test fun twoNamedVersionsAreOfferedInServerOrder() {
        val offered = MediaVersions.offered(
            listOf(source("p", " 2D ", 466, 1_338_921_064), source("q", "3D", 466, 780_172_500))
        )
        assertEquals(listOf("p", "q"), offered.map { it.id })
        assertEquals(listOf("2D", "3D"), offered.map { it.label })
        assertTrue(offered[1].detail, offered[1].detail.startsWith("466p · MP4 · 780"))
    }

    @Test fun anUnnamedVersionIsDescribedByItsFile() =
        assertEquals(
            listOf("1080p · MP4", "2160p · MP4"),
            MediaVersions.offered(listOf(source("p", height = 1080), source("q", height = 2160))).map { it.label },
        )

    @Test fun identicalNamesAreToldApartByDetail() {
        val offered = MediaVersions.offered(
            listOf(source("p", "Extended", 1080), source("q", "Extended", 2160))
        )
        assertEquals(listOf("Extended (1080p · MP4)", "Extended (2160p · MP4)"), offered.map { it.label })
    }

    @Test fun aSavedPrimaryMatchesNoPreferenceAndTheExplicitPrimary() {
        assertTrue(MediaVersions.savedCopyMatches(null, null, "item"))
        assertTrue(MediaVersions.savedCopyMatches(null, "item", "item"))
        assertTrue(MediaVersions.savedCopyMatches("item", null, "item"))
    }

    @Test fun aSavedTwoDDoesNotStandInForTheChosenThreeD() {
        assertEquals(false, MediaVersions.savedCopyMatches(null, "src-3d", "item"))
        assertEquals(false, MediaVersions.savedCopyMatches("src-3d", null, "item"))
        assertTrue(MediaVersions.savedCopyMatches("src-3d", "src-3d", "item"))
    }

    @Test fun savedCopyNoteNamesTheSavedVersionWhenItIsNotTheSelectedOne() {
        val versions = listOf(MediaVersion("item", "2D", ""), MediaVersion("src-3d", "3D", ""))
        fun note(saved: String?, selected: String, has: Boolean = true) =
            MediaVersions.savedCopyNote(has, saved, selected, "item", versions)
        assertEquals("The saved copy is 2D. Remove it to save this version instead.", note(null, "src-3d"))
        assertEquals("The saved copy is 3D. Remove it to save this version instead.", note("src-3d", "item"))
        assertNull(note(null, "item"))
        assertNull(note("src-3d", "src-3d"))
        assertNull(note(null, "src-3d", has = false))
    }
}
