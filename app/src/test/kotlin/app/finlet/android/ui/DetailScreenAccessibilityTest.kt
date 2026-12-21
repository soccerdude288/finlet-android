package app.finlet.android.ui

import app.finlet.core.jellyfin.PersonInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class DetailScreenAccessibilityTest {
    @Test
    fun namedRoleIsAnnouncedWithNameOnce() {
        val announcement = personTileAnnouncement(
            PersonInfo(id = "actor", name = "Idina Menzel", role = "Elsa", type = "Actor"),
        )

        assertEquals("Idina Menzel, Elsa", announcement)
        assertEquals(1, "Idina Menzel".toRegex().findAll(announcement).count())
    }

    @Test
    fun typeIsUsedWhenRoleIsMissing() {
        assertEquals(
            "Chris Buck, Director",
            personTileAnnouncement(PersonInfo(id = "director", name = "Chris Buck", type = "Director")),
        )
    }

    @Test
    fun nameAloneIsAnnouncedWhenRoleAndTypeAreMissing() {
        assertEquals(
            "Jennifer Lee",
            personTileAnnouncement(PersonInfo(id = "writer", name = "Jennifer Lee")),
        )
    }
}
