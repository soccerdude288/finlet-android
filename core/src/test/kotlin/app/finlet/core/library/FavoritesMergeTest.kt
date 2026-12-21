package app.finlet.core.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FavoritesMergeTest {
    private fun merged(
        local: Set<String>, server: Set<String>, baseline: Set<String>?, protectedIds: Set<String> = emptySet(),
    ) = FavoritesMerge.merged(local, server, baseline, protectedIds)

    @Test fun firstSyncIsAUnion() = assertEquals(setOf("a", "b"), merged(setOf("a"), setOf("b"), null))

    @Test fun aHeartRemovedElsewhereGoes() =
        assertEquals(setOf("b"), merged(setOf("a", "b"), setOf("b"), setOf("a", "b")))

    @Test fun aHeartTheServerNeverHadStays() =
        assertEquals(setOf("a", "c"), merged(setOf("a", "c"), setOf("a"), setOf("a")))

    @Test fun aToggleInFlightKeepsItsLocalState() =
        assertEquals(setOf("a"), merged(setOf("a"), setOf("b"), setOf("a", "b"), setOf("a", "b")))

    @Test fun theQueryAsksRecursivelyForFavorites() {
        assertTrue(FavoritesMerge.serverQuery.recursive)
        assertEquals(true, FavoritesMerge.serverQuery.isFavorite)
    }
}
