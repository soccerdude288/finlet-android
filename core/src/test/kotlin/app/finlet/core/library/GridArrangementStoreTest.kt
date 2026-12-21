package app.finlet.core.library

import app.finlet.core.persistence.PersistenceStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GridArrangementStoreTest {
    @get:Rule val temp = TemporaryFolder()

    private lateinit var root: File
    private lateinit var persistence: PersistenceStore
    private lateinit var store: GridArrangementStore

    @Before
    fun setUp() {
        root = temp.newFolder()
        persistence = PersistenceStore(root)
        store = GridArrangementStore(persistence)
    }

    @Test
    fun everythingRoundTrips() {
        val chosen = GridArrangement(
            sort = GridSort.RELEASE_YEAR,
            reversed = true,
            genre = "Comedy",
            type = GridTypeFilter.MOVIES,
            unwatchedOnly = true,
        )
        store.save(chosen, "grids.s|kid", "genre-Sci-Fi/Fantasy")
        assertEquals(chosen, GridArrangementStore(PersistenceStore(root)).load("grids.s|kid", "genre-Sci-Fi/Fantasy"))
    }

    @Test
    fun aKidNeverInheritsAGrownUpsChoice() {
        store.save(GridArrangement(sort = GridSort.RELEASE_YEAR, genre = "Horror"), "grids.s|dad", "lib")
        assertEquals(GridArrangement(), store.load("grids.s|kid", "lib"))
        assertEquals(GridArrangement(), store.load(null, "lib"))
    }

    @Test
    fun choicesAreSeparatePerGridAndClearingRemovesTheEntry() {
        store.save(GridArrangement(genre = "Family"), "grids.s|p", "movies")
        assertEquals(GridArrangement(), store.load("grids.s|p", "shows"))
        assertTrue(persistence.exists("grids.s|p"))
        store.save(GridArrangement(), "grids.s|p", "movies")
        assertFalse(persistence.exists("grids.s|p"))
    }

    @Test
    fun nobodySignedInPersistsNothing() {
        store.save(GridArrangement(genre = "Family"), null, "movies")
        assertEquals(0, root.listFiles()!!.size)
    }

    @Test
    fun entriesFromBeforeTheNewFieldsStillLoad() {
        File(root, "grids.s|p.json").writeText("""{"old":{"sort":"recentlyAdded","genre":"Drama"}}""")
        assertEquals(
            GridArrangement(sort = GridSort.RECENTLY_ADDED, genre = "Drama"),
            store.load("grids.s|p", "old"),
        )
    }

    @Test
    fun anUnknownStoredSortFallsBackToTheDefault() {
        File(root, "grids.s|p.json").writeText("""{"lib":{"sort":"kidUseful","genre":"X"}}""")
        assertEquals(GridArrangement(), store.load("grids.s|p", "lib"))
    }
}
