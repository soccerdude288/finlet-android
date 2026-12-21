package app.finlet.android.data

import app.finlet.core.library.TopShelfSnapshot
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeProgramSyncTest {
    private class FakeTable : HomeProgramTable {
        class Row(var write: HomeProgramRow, var browsable: Boolean = true)

        val rows = LinkedHashMap<Long, Row>()
        var nextId = 1L
        var missing = false
        var readFails = false
        var deleteAllFails = 0
        var refuse: String? = null
        val log = mutableListOf<String>()

        override fun rows(): List<ExistingRow>? {
            if (readFails) error("provider died")
            if (missing) return null
            return rows.map { (id, row) -> ExistingRow(id, row.write.item.id, row.browsable, row.write.engagementMillis) }
        }

        override fun insert(write: HomeProgramRow): Boolean {
            if (write.item.id == refuse) return false
            log += "insert ${write.item.id}"
            rows[nextId++] = Row(write)
            return true
        }

        override fun update(rowId: Long, write: HomeProgramRow): Boolean {
            log += "update ${write.item.id}"
            rows[rowId]?.write = write
            return rowId in rows
        }

        override fun delete(rowId: Long) {
            log += "delete ${rows.remove(rowId)?.write?.item?.id}"
        }

        override fun deleteAll() {
            if (deleteAllFails-- > 0) error("provider died")
            log += "deleteAll"
            rows.clear()
        }

        fun ids() = rows.values.map { it.write.item.id }
    }

    private class FakeRemovals : HomeProgramRemovals {
        var kept = emptyMap<String, Long>()
        override fun load() = kept
        override fun save(removed: Map<String, Long>) { kept = removed }
    }

    private val table = FakeTable()
    private val removals = FakeRemovals()
    private val logged = mutableListOf<String>()
    private val sync = HomeProgramSync(table, removals, { what, _ -> logged += what }, now = { 5_000_000 })

    private fun item(id: String, engaged: Long? = 1_000) = TopShelfSnapshot.Item(
        id = id, title = id, displayURL = "finlet://item/$id", playURL = "finlet://play/$id", lastEngagementMillis = engaged,
    )

    private fun show(vararg items: TopShelfSnapshot.Item) =
        sync.show(items.toList()) { TopShelfSnapshot.SectionKind.CONTINUE }

    @Test fun rewritesInPlaceByItemId() {
        assertTrue(show(item("a"), item("b")))
        table.log.clear()
        assertTrue(show(item("b", 2_000), item("c")))
        assertEquals(listOf("delete a", "update b", "insert c"), table.log)
        assertEquals(listOf("b", "c"), table.ids())
        assertEquals(2_000L, table.rows.values.first().write.engagementMillis)
    }

    @Test fun whatTheViewerTookOffStaysOffAcrossASignOut() {
        show(item("a"), item("b"))
        table.rows.values.first().browsable = false
        assertTrue(sync.clear())
        assertTrue(table.rows.isEmpty())
        show(item("a"), item("b"))
        assertEquals(listOf("b"), table.ids())
        show(item("a", 4_000_000), item("b"))
        assertEquals("watched again", setOf("a", "b"), table.ids().toSet())
        assertTrue(removals.kept.isEmpty())
    }

    @Test fun aRowThatWentMeanwhileIsWrittenAgain() {
        show(item("a"))
        val stale = object : HomeProgramTable by table {
            override fun rows() = table.rows().also { table.rows.clear() }
        }
        assertTrue(HomeProgramSync(stale, removals, { _, _ -> }).show(listOf(item("a"))) { TopShelfSnapshot.SectionKind.NEXT })
        assertEquals(listOf("a"), table.ids())
    }

    @Test fun aRefusedRowIsLoggedAndDoesntStopTheRest() {
        table.refuse = "a"
        assertFalse(show(item("a"), item("b")))
        assertEquals(listOf("b"), table.ids())
        assertEquals(1, logged.size)
    }

    @Test fun unreadableRowsComeDownRatherThanStayUpUnchecked() {
        show(item("r-rated"))
        table.readFails = true
        assertFalse(show(item("a")))
        assertTrue(table.rows.isEmpty())
        assertTrue(logged.isNotEmpty())
        show(item("b"))
        assertFalse("still blind, so still not cleared of doubt", show(item("b")))
    }

    @Test fun clearDeletesEvenWhenItCantRead() {
        show(item("a"))
        table.readFails = true
        assertTrue(sync.clear())
        assertTrue(table.rows.isEmpty())
    }

    @Test fun aTvWithoutTheTableIsNotAFailure() {
        table.missing = true
        assertTrue(show(item("a")))
        assertTrue(sync.clear())
        assertTrue(logged.isEmpty())
        assertTrue(table.log.isEmpty())
    }

    @Test fun anItemOfNoKnownKindIsNotWritten() {
        assertTrue(sync.show(listOf(item("a"))) { null })
        assertTrue(table.rows.isEmpty())
    }

    // The publisher's thread and order

    private fun snapshot(vararg ids: String) = TopShelfSnapshot(
        listOf(TopShelfSnapshot.Section("Keep Watching", ids.map { item(it) }, TopShelfSnapshot.SectionKind.CONTINUE)),
        Instant.EPOCH,
    )

    private fun TestScope.publisher(channel: WatchNextChannel) =
        WatchNextPublisher(channel, this, StandardTestDispatcher(testScheduler))

    @Test fun theCallerNeverTouchesTheProvider() = runTest {
        val channel = FakeWatchNextChannel()
        val publisher = publisher(channel)
        publisher.update(snapshot("a"))
        publisher.clear()
        assertEquals(0, channel.publishCount + channel.clearCount)
        advanceUntilIdle()
        assertEquals("the clear overtook it", 0, channel.publishCount)
        assertEquals(1, channel.clearCount)
    }

    @Test fun onlyTheNewestWaitingShelfIsWritten() = runTest {
        val channel = FakeWatchNextChannel()
        val publisher = publisher(channel)
        publisher.update(snapshot("a"))
        publisher.update(snapshot("b"))
        advanceUntilIdle()
        assertEquals(1, channel.publishCount)
        assertEquals("b", channel.lastSnapshot!!.sections.single().items.single().id)
    }

    @Test fun aFailedWriteIsTriedAgainNextTime() = runTest {
        val channel = FakeWatchNextChannel().apply { succeeds = false }
        val publisher = publisher(channel)
        publisher.update(snapshot("a"))
        advanceUntilIdle()
        channel.succeeds = true
        publisher.update(snapshot("a"))
        advanceUntilIdle()
        publisher.update(snapshot("a"))
        advanceUntilIdle()
        assertEquals("once failed, once written, once skipped", 2, channel.publishCount)
    }

    @Test fun aFailedClearIsRetriedUntilANewerShelfTakesOver() = runTest {
        val channel = FakeWatchNextChannel().apply { succeeds = false }
        val publisher = publisher(channel)
        publisher.clear()
        advanceUntilIdle()
        assertEquals(3, channel.clearCount)

        publisher.clear()
        runCurrent()
        channel.succeeds = true
        publisher.update(snapshot("a"))
        advanceUntilIdle()
        assertEquals(4, channel.clearCount)
        assertEquals("a", channel.lastSnapshot?.sections?.single()?.items?.single()?.id)
        publisher.clear()
        advanceUntilIdle()
        assertNull(channel.lastSnapshot)
    }
}
