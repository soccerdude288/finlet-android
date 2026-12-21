package app.finlet.core.library

import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CollectionMembershipTest {
    private fun item(id: String, rating: String? = "G", type: JellyfinItemType = JellyfinItemType.MOVIE) =
        MediaItem(id = id, name = id, type = type, officialRating = rating)

    private val aladdin = item("a")
    private val sequel = item("b")
    private val grown = item("r", "R")
    private val boxSet = MediaItem(id = "bs", name = "Aladdin Collection", type = JellyfinItemType.BOX_SET)
    private val kidVisible: (List<MediaItem>) -> List<MediaItem> = { list -> list.filter { it.officialRating != "R" } }

    private fun rows(
        sets: List<CollectionRow>,
        isBlocked: (MediaItem) -> Boolean = { false },
        visible: (List<MediaItem>) -> List<MediaItem> = kidVisible,
    ) = CollectionMembership.rows("a", CollectionMembership.index(sets), isBlocked, visible)

    @Test fun theTitleItselfAndBlockedMembersAreLeftOut() {
        val found = rows(listOf(CollectionRow(boxSet, listOf(aladdin, sequel, grown))))
        assertEquals(listOf("b"), found.single().members.map { it.id })
        assertEquals("Part of the Trolls Collection", CollectionMembership.rowTitle("The Trolls Collection"))
        assertEquals("Part of The Dark Knight", CollectionMembership.rowTitle("The Dark Knight"))
        assertEquals("Part of the Aladdin Collection", found.single().title)
    }

    @Test fun noRowWhenNothingElseIsVisibleOrTheSetIsBlocked() {
        assertTrue(rows(listOf(CollectionRow(boxSet, listOf(aladdin, grown)))).isEmpty())
        assertTrue(rows(listOf(CollectionRow(boxSet, listOf(aladdin, sequel))), isBlocked = { true }).isEmpty())
    }

    @Test fun aCatchAllShelfIsNotAFranchise() {
        val shelf = boxSet.copy(id = "kids", name = "Kids")
        val show = item("sh", type = JellyfinItemType.SERIES)
        val found = rows(
            listOf(
                CollectionRow(boxSet, listOf(aladdin, sequel)),
                CollectionRow(shelf, listOf(aladdin, sequel, show)),
            )
        )
        assertEquals(listOf("bs"), found.map { it.boxSet.id })
        assertFalse(CollectionMembership.isFranchise((0..CollectionMembership.FRANCHISE_MAX_MEMBERS).map { item("$it") }))
        assertFalse(CollectionMembership.isFranchise(emptyList()))
    }

    @Test fun theSmallestFranchiseComesFirst() {
        val big = boxSet.copy(id = "big", name = "A big one")
        val found = rows(
            listOf(CollectionRow(big, listOf(aladdin, sequel, item("c"))), CollectionRow(boxSet, listOf(aladdin, sequel)))
        )
        assertEquals(listOf("bs", "big"), found.map { it.boxSet.id })
    }

    @Test fun aSetNotNamedCollectionReadsPlainly() =
        assertEquals("Part of Grown-Ups", CollectionMembership.rowTitle(" Grown-Ups "))
}
