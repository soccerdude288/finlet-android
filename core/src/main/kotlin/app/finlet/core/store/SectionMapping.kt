package app.finlet.core.store

import java.util.Locale

/**
 * CatalogEntry -> StoreSection, plus the sparse-section fold. Port of the Swift
 * `SectionMapping`: pure, and shuffled input gives identical output.
 */
object SectionMapping {
    /** A section keeps its own aisle at this many boxes or more; less folds. */
    const val MERGE_THRESHOLD = 8

    /** The Returns cart holds two shelves of four. */
    const val RETURNS_CAP = 8

    /** Staff Picks (favourites) cap at one bay's worth. */
    const val STAFF_PICKS_CAP = 8

    /** The New Releases wall is a fixed fraction of the library, clamped. */
    fun newReleasesCap(catalogSize: Int): Int = minOf(24, maxOf(4, catalogSize / 6))

    /** Keys are lowercase. Kid rows only PROPOSE kids; the rating gate decides. */
    private val genreSections: Map<String, StoreSection> = mapOf(
        "animation" to StoreSection.KIDS,
        "family" to StoreSection.KIDS,
        "children" to StoreSection.KIDS,
        "children's" to StoreSection.KIDS,
        "kids" to StoreSection.KIDS,
        "horror" to StoreSection.HORROR,
        "science fiction" to StoreSection.SCI_FI_FANTASY,
        "science-fiction" to StoreSection.SCI_FI_FANTASY,
        "sci-fi" to StoreSection.SCI_FI_FANTASY,
        "sci fi" to StoreSection.SCI_FI_FANTASY,
        "scifi" to StoreSection.SCI_FI_FANTASY,
        "sci-fi & fantasy" to StoreSection.SCI_FI_FANTASY,
        "fantasy" to StoreSection.SCI_FI_FANTASY,
        "action" to StoreSection.ACTION,
        "adventure" to StoreSection.ACTION,
        "action & adventure" to StoreSection.ACTION,
        "comedy" to StoreSection.COMEDY,
        "thriller" to StoreSection.THRILLER,
        "suspense" to StoreSection.THRILLER,
        "crime" to StoreSection.THRILLER,
        "mystery" to StoreSection.THRILLER,
        "romance" to StoreSection.ROMANCE,
        "romantic" to StoreSection.ROMANCE,
        "documentary" to StoreSection.DOCUMENTARY,
        "documentaries" to StoreSection.DOCUMENTARY,
        "drama" to StoreSection.DRAMA,
    )

    /**
     * Decision order for multi-genre titles, first match wins. Not the walk
     * order: scarce, identity-bearing genres outrank broad ones, and a
     * pre-1980 drama is a classic first.
     */
    private val priority = listOf(
        StoreSection.KIDS, StoreSection.HORROR, StoreSection.SCI_FI_FANTASY, StoreSection.ACTION,
        StoreSection.COMEDY, StoreSection.THRILLER, StoreSection.ROMANCE, StoreSection.DOCUMENTARY,
        StoreSection.CLASSICS, StoreSection.DRAMA,
    )

    /** Acyclic and ends at CATALOG, so the fold cannot oscillate. */
    private val mergeChain: Map<StoreSection, StoreSection> = mapOf(
        StoreSection.HORROR to StoreSection.THRILLER,
        StoreSection.THRILLER to StoreSection.CATALOG,
        StoreSection.SCI_FI_FANTASY to StoreSection.ACTION,
        StoreSection.ACTION to StoreSection.CATALOG,
        StoreSection.ROMANCE to StoreSection.DRAMA,
        StoreSection.COMEDY to StoreSection.DRAMA,
        StoreSection.DOCUMENTARY to StoreSection.DRAMA,
        StoreSection.CLASSICS to StoreSection.DRAMA,
        StoreSection.DRAMA to StoreSection.CATALOG,
        StoreSection.TV_SHOWS to StoreSection.CATALOG,
    )

    /** Never fold, and keep their selection order instead of the alphabet. */
    val featureSections: Set<StoreSection> =
        setOf(StoreSection.NEW_RELEASES, StoreSection.RETURNS, StoreSection.STAFF_PICKS)

    private val shelfOrder: Comparator<CatalogEntry> =
        Comparator<CatalogEntry> { a, b -> SwiftStringOrder.compare(a.sortTitle, b.sortTitle) }
            .thenComparing { a, b -> SwiftStringOrder.compare(a.id, b.id) }

    /** A Kids Corner with more of the stock than this is not a corner. */
    const val KIDS_SHARE = 0.4

    /**
     * The highest rating the Kids Corner takes in this library. [from] in a
     * mixed house; lower where nearly everything is for children (a kid's own
     * store above all), so that their films stand in aisles by genre too. -1 is
     * no Kids Corner at all.
     */
    fun kidsRank(entries: List<CatalogEntry>, from: Int = StoreCatalog.KIDS_MAX_RANK): Int {
        val ranks = entries.filter { section(it, from) == StoreSection.KIDS }.mapNotNull { it.ratingRank }
        var rank = from
        while (rank >= 0 && ranks.count { it <= rank } > entries.size * KIDS_SHARE) rank--
        return rank
    }

    /** Kids gate -> genre priority -> classics by year -> catalog. */
    fun section(entry: CatalogEntry, kidsMaxRank: Int = StoreCatalog.KIDS_MAX_RANK): StoreSection {
        val hits = HashSet<StoreSection>()
        for (genre in entry.genres) {
            val key = genre.trim { it == '\t' || it.category == CharCategory.SPACE_SEPARATOR }
                .lowercase(Locale.ROOT)
            genreSections[key]?.let { hits.add(it) }
        }
        val isKids = StoreSection.KIDS in hits && entry.ratingRank != null && entry.ratingRank <= kidsMaxRank
        if (entry.kind == CatalogKind.SERIES) return if (isKids) StoreSection.KIDS else StoreSection.TV_SHOWS
        for (candidate in priority) {
            when (candidate) {
                StoreSection.KIDS -> if (isKids) return StoreSection.KIDS
                StoreSection.CLASSICS ->
                    if (entry.premiereYear != null && entry.premiereYear < 1980) return StoreSection.CLASSICS
                else -> if (candidate in hits) return candidate
            }
        }
        return StoreSection.CATALOG
    }

    /**
     * Feature shelves first and exclusively (the tape on the Returns cart is
     * NOT also in its aisle), then one section per entry, the sparse fold, and
     * alphabetical shelf order. CATALOG is always present, if only empty.
     */
    fun assign(
        entries: List<CatalogEntry>,
        kidsMaxRank: Int = StoreCatalog.KIDS_MAX_RANK,
    ): SectionedCatalog {
        val placements = HashMap<StoreSection, MutableList<CatalogEntry>>()
        val taken = HashSet<String>()
        val byId = Comparator<CatalogEntry> { a, b -> SwiftStringOrder.compare(a.id, b.id) }

        fun feature(section: StoreSection, picked: List<CatalogEntry>) {
            picked.forEach { taken.add(it.id) }
            if (picked.isNotEmpty()) placements[section] = picked.toMutableList()
        }
        feature(
            StoreSection.RETURNS,
            entries.filter { it.lastPlayedAt != null }
                .sortedWith(compareByDescending<CatalogEntry> { it.lastPlayedAt }.then(byId))
                .take(RETURNS_CAP),
        )
        feature(
            StoreSection.STAFF_PICKS,
            entries.filter { it.isFavorite && it.id !in taken }.sortedWith(shelfOrder).take(STAFF_PICKS_CAP),
        )
        feature(
            StoreSection.NEW_RELEASES,
            entries.filter { it.addedAt != null && it.id !in taken }
                .sortedWith(compareByDescending<CatalogEntry> { it.addedAt }.then(byId))
                .take(newReleasesCap(entries.size)),
        )

        for (entry in entries.sortedWith(byId)) {
            if (entry.id !in taken) placements.getOrPut(section(entry, kidsMaxRank)) { ArrayList() }.add(entry)
        }

        // Fold the first sparse section in taxonomy order and rescan: a host
        // that is still sparse after absorbing folds onward on a later scan.
        val merged = HashMap<StoreSection, StoreSection>()
        do {
            val source = StoreSection.entries.firstOrNull { s ->
                s in mergeChain && placements[s]?.let { it.size < MERGE_THRESHOLD } == true
            } ?: break
            val target = mergeChain.getValue(source)
            val sparse = placements.remove(source).orEmpty()
            placements.getOrPut(target) { ArrayList() }.addAll(sparse)
            merged[source] = target
        } while (true)

        val ordered = LinkedHashMap<StoreSection, List<CatalogEntry>>()
        for (section in StoreSection.entries) {
            val list = placements[section]
                ?: if (section == StoreSection.CATALOG) mutableListOf() else continue
            if (section !in featureSections) list.sortWith(shelfOrder)
            ordered[section] = list
        }
        return SectionedCatalog(ordered, merged.toSortedMap())
    }
}
