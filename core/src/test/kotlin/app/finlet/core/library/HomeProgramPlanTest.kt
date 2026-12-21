package app.finlet.core.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeProgramPlanTest {
    private fun item(id: String, engaged: Long? = null) =
        TopShelfSnapshot.Item(id = id, title = id, displayURL = "finlet://item/$id", lastEngagementMillis = engaged)

    private fun row(rowId: Long, id: String?, browsable: Boolean = true, engaged: Long = 0) =
        ExistingHomeProgram(rowId, id, browsable, engaged)

    private fun plan(
        wanted: List<TopShelfSnapshot.Item>,
        existing: List<ExistingHomeProgram> = emptyList(),
        removed: Map<String, Long> = emptyMap(),
        now: Long = 1_000_000,
    ) = HomeProgramPlan.make(wanted, existing, removed, now)

    @Test fun updatesInPlaceAndDeletesOnlyWhatIsNotWanted() {
        val plan = plan(listOf(item("a", 10), item("b", 20)), listOf(row(1, "a"), row(2, "gone")))
        assertEquals(listOf(1L to "a"), plan.updates.map { it.first to it.second.item.id })
        assertEquals(listOf("b"), plan.inserts.map { it.item.id })
        assertEquals(listOf(2L), plan.deletes)
    }

    @Test fun nothingWantedTakesEverythingDown() {
        val plan = plan(emptyList(), listOf(row(1, "a"), row(2, "b")))
        assertEquals(listOf(1L, 2L), plan.deletes.sorted())
        assertTrue(plan.updates.isEmpty() && plan.inserts.isEmpty())
    }

    @Test fun duplicateAndUnnamedRowsGo() {
        val plan = plan(listOf(item("a", 1)), listOf(row(1, "a"), row(2, "a"), row(3, null)))
        assertEquals(listOf(1L), plan.updates.map { it.first })
        assertEquals(listOf(2L, 3L), plan.deletes.sorted())
    }

    @Test fun aTitleTheViewerRemovedStaysOffUntilTheyWatchItAgain() {
        val removedRow = listOf(row(1, "a", browsable = false, engaged = 500_000))
        val first = plan(listOf(item("a", 500_000)), removedRow)
        assertEquals(listOf(1L), first.deletes)
        assertTrue(first.inserts.isEmpty())
        assertEquals(mapOf("a" to 500_000L), first.removed)

        // The same stop, stamped a second later by the server.
        val same = plan(listOf(item("a", 501_000)), removed = first.removed)
        assertTrue(same.inserts.isEmpty())

        val again = plan(listOf(item("a", 900_000)), removed = first.removed)
        assertEquals(listOf("a"), again.inserts.map { it.item.id })
        assertTrue("watched again, so no longer removed", again.removed.isEmpty())
    }

    @Test fun aRemovedNextEpisodeStaysOffWhileItHasNoTimeOfItsOwn() {
        assertTrue(plan(listOf(item("next")), removed = mapOf("next" to 1L)).inserts.isEmpty())
    }

    @Test fun withoutATimeOfItsOwnARowKeepsItsPlaceInOrder() {
        val fresh = plan(listOf(item("a"), item("b")), now = 1_000)
        assertEquals(listOf(1_000L, 999L), fresh.inserts.map { it.engagementMillis })
        val later = plan(listOf(item("a"), item("b")), listOf(row(1, "a", engaged = 1_000), row(2, "b", engaged = 999)), now = 9_000)
        assertEquals(listOf(1_000L, 999L), later.updates.map { it.second.engagementMillis })
    }

    @Test fun removalsAreBounded() {
        val many = (0 until HomeProgramPlan.MAX_REMOVED + 50).associate { "i$it" to it.toLong() }
        val kept = plan(emptyList(), removed = many).removed
        assertEquals(HomeProgramPlan.MAX_REMOVED, kept.size)
        assertTrue("the oldest go first", "i0" !in kept && "i249" in kept)
    }

    @Test fun clearingRemembersWhatWasRemovedAndNothingElse() {
        val existing = listOf(row(1, "a", browsable = false, engaged = 7), row(2, "b"))
        assertEquals(mapOf("a" to 7L, "old" to 3L), HomeProgramPlan.noteRemoved(existing, mapOf("old" to 3L)))
    }
}
