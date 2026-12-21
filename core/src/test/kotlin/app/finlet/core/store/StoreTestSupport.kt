package app.finlet.core.store

/** Synthetic catalogs shared by the store tests: fixed, no clock, no unseeded randomness. */
internal object StoreTestSupport {
    fun entry(i: Int) = CatalogEntry(
        id = "item-%04d".format(i),
        title = "Movie $i",
        sortTitle = "MOVIE %04d".format(i),
        genres = emptyList(),
        ratingRank = null,
        premiereYear = 1990 + (i % 20),
        isFavorite = false,
        blurHash = null,
        primaryImageTag = null,
    )

    /** Family-library skew: unequal sections, no randomness. */
    private val pattern = listOf(
        StoreSection.KIDS, StoreSection.KIDS, StoreSection.ACTION, StoreSection.ACTION,
        StoreSection.COMEDY, StoreSection.COMEDY, StoreSection.HORROR, StoreSection.SCI_FI_FANTASY,
        StoreSection.THRILLER, StoreSection.ROMANCE, StoreSection.DRAMA, StoreSection.DRAMA,
        StoreSection.DOCUMENTARY, StoreSection.CLASSICS, StoreSection.CATALOG, StoreSection.CATALOG,
    )

    fun catalog(n: Int): SectionedCatalog =
        SectionedCatalog((0 until n).groupBy({ pattern[it % pattern.size] }, { entry(it) }))

    /** The same with all three feature shelves stocked. */
    fun featureCatalog(n: Int): SectionedCatalog = SectionedCatalog(
        catalog(n).placements + mapOf(
            StoreSection.NEW_RELEASES to (0 until 10).map { entry(10_000 + it) },
            StoreSection.RETURNS to (0 until 6).map { entry(20_000 + it) },
            StoreSection.STAFF_PICKS to (0 until 8).map { entry(30_000 + it) },
        ),
    )

    private val genrePool = listOf(
        "Action", "Comedy", "Drama", "Horror", "Science Fiction", "Thriller", "Romance",
        "Documentary", "Animation", "Family", "Western", "Fantasy", "Mystery",
    )

    /** A whole made-up library, drawn exactly as the Swift golden generator draws it. */
    fun library(n: Int, seed: ULong = 99uL): List<CatalogEntry> {
        val rng = SplitMix64(seed)
        fun draw(below: Int) = (rng.next() % below.toULong()).toInt()
        return (0 until n).map { i ->
            val g1 = genrePool[draw(genrePool.size)]
            val g2 = genrePool[draw(genrePool.size)]
            val rank = draw(7)
            val year = 1950 + draw(75)
            val favorite = draw(20) == 0
            val played = draw(10) == 0
            val series = draw(6) == 0
            val word = draw(100_000)
            val added = draw(1_000_000).toDouble()
            CatalogEntry(
                id = "id$i", title = "T $word", sortTitle = "T $word", genres = listOf(g1, g2),
                ratingRank = if (rank == 6) null else rank, premiereYear = year, isFavorite = favorite,
                blurHash = null, primaryImageTag = null,
                kind = if (series) CatalogKind.SERIES else CatalogKind.MOVIE,
                addedAt = added,
                lastPlayedAt = if (played) draw(1_000_000).toDouble() else null,
            )
        }
    }

    fun store(n: Int, seed: ULong = 99uL): VideoStore = VideoStore.build(library(n, seed), 7uL)

    fun featureStore(n: Int): VideoStore {
        val catalog = featureCatalog(n)
        return VideoStore(catalog, StoreLayoutSolver.solve(catalog, 5uL))
    }

    fun walkOrderedIds(catalog: SectionedCatalog): List<String> =
        StoreSection.entries.flatMap { s -> catalog.placements[s].orEmpty().map { it.id } }

    fun box(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float) =
        Box3(Vec3(x0, y0, z0), Vec3(x1, y1, z1))

    /** Every float of a blueprint, hashed: the Swift generator does the same. */
    fun digest(b: StoreBlueprint): ULong {
        val v = ArrayList<ULong>()
        fun f(x: Float) = v.add((x + 0f).toRawBits().toUInt().toULong())
        fun vec(a: Vec3) { f(a.x); f(a.y); f(a.z) }
        fun box(a: Box3) { vec(a.min); vec(a.max) }
        v.add(b.contentHash)
        box(b.layout.roomBounds)
        b.layout.colliders.forEach { box(it) }
        for (s in b.layout.slots) { v.add(StableHash.hash(s.itemId)); box(s.frame); vec(s.facing) }
        vec(b.layout.spawnPosition)
        f(b.layout.spawnYaw)
        for (s in b.sections) {
            v.add(StableHash.hash(s.section.raw))
            s.bayIndices.forEach { v.add(it.toULong()) }
            vec(s.signPosition)
        }
        for (x in b.fixtures) {
            v.add(StableHash.hash(x.kind.raw))
            box(x.box)
            vec(x.facing)
            v.add((x.colliderIndex ?: 9999).toULong())
        }
        b.walkGraph.nodes.forEach { vec(it) }
        for (e in b.walkGraph.edges) { v.add(e.a.toULong()); v.add(e.b.toULong()) }
        return StableHash.combine(v)
    }
}
