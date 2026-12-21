package app.finlet.android.ui

import app.finlet.android.download.SaveMark
import org.junit.Assert.assertEquals
import org.junit.Test

class PosterCardAccessibilityTest {
    @Test
    fun plainCardSpeaksTitleOnce() {
        assertEquals(
            PosterCardAnnouncement("The Movie", null),
            posterCardAnnouncement("The Movie", played = false, resumeFraction = null, unavailableOffline = false),
        )
    }

    @Test
    fun newIsSpokenOnlyForUnwatchedTitles() {
        assertEquals(
            PosterCardAnnouncement("The Movie", "New"),
            posterCardAnnouncement(
                "The Movie", played = false, resumeFraction = null, unavailableOffline = false, isNew = true,
            ),
        )
        assertEquals(
            PosterCardAnnouncement("The Movie", "Watched"),
            posterCardAnnouncement(
                "The Movie", played = true, resumeFraction = null, unavailableOffline = false, isNew = true,
            ),
        )
    }

    @Test
    fun detailIsSpokenBeforeTheState() {
        assertEquals(
            PosterCardAnnouncement("The Movie", "24 min, Resume at 50 percent"),
            posterCardAnnouncement(
                "The Movie", played = false, resumeFraction = 0.5, unavailableOffline = false, detail = "24 min",
            ),
        )
    }

    @Test
    fun watchedAndResumeStatesAreSpokenTogether() {
        assertEquals(
            PosterCardAnnouncement("The Movie", "Watched, Resume at 50 percent"),
            posterCardAnnouncement("The Movie", played = true, resumeFraction = 0.5, unavailableOffline = false),
        )
    }

    @Test
    fun offlineLockIsSpokenWithOtherCardState() {
        assertEquals(
            PosterCardAnnouncement("The Movie", "Resume at 25 percent, Unavailable offline"),
            posterCardAnnouncement("The Movie", played = false, resumeFraction = 0.25, unavailableOffline = true),
        )
        assertEquals(
            PosterCardAnnouncement("The Movie", "Watched, Unavailable offline"),
            posterCardAnnouncement("The Movie", played = true, resumeFraction = null, unavailableOffline = true),
        )
    }

    @Test
    fun progressMatchesVisibleResumeBar() {
        assertEquals(
            PosterCardAnnouncement("The Movie", null),
            posterCardAnnouncement("The Movie", played = false, resumeFraction = 0.0, unavailableOffline = false),
        )
        assertEquals(
            PosterCardAnnouncement("The Movie", "Resume at 1 percent"),
            posterCardAnnouncement("The Movie", played = false, resumeFraction = 0.001, unavailableOffline = false),
        )
        assertEquals(
            PosterCardAnnouncement("The Movie", "Resume at 100 percent"),
            posterCardAnnouncement("The Movie", played = false, resumeFraction = 1.5, unavailableOffline = false),
        )
    }

    @Test
    fun voiceSearchTakesTheFirstNonBlankGuess() {
        assertEquals("Bluey", voiceSearchQuery(listOf("  ", " Bluey ", "blue E")))
        assertEquals(null, voiceSearchQuery(null))
        assertEquals(null, voiceSearchQuery(listOf("", "  ")))
    }

    @Test fun voiceSearchNamesOneRecognizerSoTheTvNeverAsksWhich() {
        val google = "com.google.android.katniss"
        // "android" is the chooser: no default has been set.
        assertEquals(google, voiceRecognizer(listOf("com.other", google), preferred = "android"))
        assertEquals("com.other", voiceRecognizer(listOf("com.other", google), preferred = "com.other"))
        assertEquals("com.other", voiceRecognizer(listOf("com.other", "com.third"), preferred = null))
        assertEquals(null, voiceRecognizer(emptyList(), preferred = "android"))
    }

    @Test
    fun savingIsSpokenWithTheOtherCardState() {
        assertEquals("Saved", posterCardAnnouncement("Solo", false, null, false, save = SaveMark.SAVED).state)
        assertEquals("Watched, Some saved", posterCardAnnouncement("Bluey", true, null, false, save = SaveMark.SOME_SAVED).state)
        assertEquals(
            "New, Waiting to save",
            posterCardAnnouncement("Solo", false, null, false, isNew = true, save = SaveMark.WAITING).state,
        )
        assertEquals(
            "Couldn't save, Unavailable offline",
            posterCardAnnouncement("Solo", false, null, unavailableOffline = true, save = SaveMark.FAILED).state,
        )
        assertEquals(6, SaveMark.entries.map { it.spoken }.toSet().size)
    }
}
