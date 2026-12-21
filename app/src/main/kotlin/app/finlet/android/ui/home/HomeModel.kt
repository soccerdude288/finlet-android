package app.finlet.android.ui.home

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.finlet.android.HomeRow
import app.finlet.android.HomeRowKind
import app.finlet.core.library.CollectionRow

/** Which of Home's four faces shows (`FinletTVHomePresentation`). */
enum class HomePresentation {
    LOADING, UNREACHABLE, EMPTY, CONTENT;

    companion object {
        /** [answered]: did the server answer the last refresh; null before the first ends. */
        fun resolve(rowsEmpty: Boolean, answered: Boolean?, offline: Boolean): HomePresentation = when {
            !rowsEmpty -> CONTENT
            answered == null -> LOADING
            offline || !answered -> UNREACHABLE
            else -> EMPTY
        }
    }
}

/** One shelf as Home draws it. */
data class HomeSection(
    val row: HomeRow,
    val title: String,
    /** 16:9 cards instead of posters. */
    val wide: Boolean,
    /** OK plays instead of opening the details. */
    val plays: Boolean = false,
    /** Member counts, for the Collections shelf; it has no card menu. */
    val collectionCounts: Map<String, Int>? = null,
) {
    val key: String get() = row.key
    val isCollections: Boolean get() = collectionCounts != null

    companion object {
        const val COLLECTIONS_KEY = "collections"

        /** [collections] go after the third shelf, or the last when there are fewer. */
        fun list(rows: List<HomeRow>, collections: List<CollectionRow>, grownUp: Boolean): List<HomeSection> {
            val sections = rows.filter { it.items.isNotEmpty() }.map { of(it, grownUp) }
            if (!grownUp || collections.isEmpty() || sections.isEmpty()) return sections
            val shelf = HomeSection(
                row = HomeRow(
                    title = "Collections",
                    items = collections.map { it.boxSet },
                    kind = HomeRowKind.LIBRARY,
                    key = COLLECTIONS_KEY,
                ),
                title = "Collections",
                wide = false,
                collectionCounts = collections.associate { it.boxSet.id to it.members.size },
            )
            val at = minOf(3, sections.size)
            return sections.take(at) + shelf + sections.drop(at)
        }

        private fun of(row: HomeRow, grownUp: Boolean): HomeSection {
            val plays = row.kind == HomeRowKind.KEEP_WATCHING || row.kind == HomeRowKind.NEXT_UP
            return HomeSection(
                row = row,
                title = if (grownUp && row.kind == HomeRowKind.KEEP_WATCHING) "Continue Watching" else row.title,
                wide = plays || (row.kind == HomeRowKind.LIBRARY && row.collectionType == "homevideos"),
                plays = plays,
            )
        }
    }
}

/** Names Home's focusable things, and picks where focus goes when one is gone. */
object HomeFocus {
    const val PLAY = "hero:play"
    const val MORE_INFO = "hero:more"
    const val SURPRISE = "hero:surprise"
    const val TRY_AGAIN = "panel:retry"
    const val CHANGE_SERVER = "panel:change"
    const val WATCH_SAVED = "panel:saved"
    const val BROWSE = "panel:browse"
    const val SEARCH = "panel:search"
    const val BANNER = "banner:retry"
    const val STORE = "store:entry"

    /**
     * Waits between asks for a starting focus: the window or the list may not
     * be ready for the first (`FinletTVHomeFocusClaim`).
     */
    val CLAIM_DELAYS_MILLIS = listOf(150L, 250L, 400L, 700L, 1_000L)

    private const val CARD = "card:"

    fun card(rowKey: String, itemId: String): String = "$CARD$rowKey:$itemId"

    /** Row keys may hold colons; item ids never do. */
    fun parseCard(key: String): Pair<String, String>? {
        if (!key.startsWith(CARD)) return null
        val body = key.removePrefix(CARD)
        val split = body.lastIndexOf(':')
        return if (split < 0) null else body.substring(0, split) to body.substring(split + 1)
    }

    /** What is on screen to be focused. */
    data class Scene(
        val presentation: HomePresentation,
        val sections: List<HomeSection>,
        val hasHero: Boolean,
        val hasBanner: Boolean,
        /** Surprise Me is for kids only. */
        val hasSurprise: Boolean = true,
        /** Something is saved for this profile, so the unreachable panel offers it. */
        val hasSaved: Boolean = false,
        /** The Video Store's card, under the first shelf. */
        val hasStore: Boolean = false,
    ) {
        /** Where Home starts. */
        val entry: String?
            get() = when (presentation) {
                HomePresentation.LOADING -> null
                HomePresentation.UNREACHABLE, HomePresentation.EMPTY -> TRY_AGAIN
                HomePresentation.CONTENT ->
                    if (hasHero) PLAY else sections.firstOrNull()?.let { card(it.key, it.row.items.first().id) }
            }

        /** Where Down from the tab bar goes: the billboard, or what asks the server again. */
        val belowBar: String?
            get() = if (presentation == HomePresentation.CONTENT && !hasHero && hasBanner) BANNER else entry

        operator fun contains(key: String): Boolean = when (key) {
            PLAY, MORE_INFO -> presentation == HomePresentation.CONTENT && hasHero
            SURPRISE -> presentation == HomePresentation.CONTENT && hasHero && hasSurprise
            STORE -> presentation == HomePresentation.CONTENT && hasStore && sections.isNotEmpty()
            BANNER -> presentation == HomePresentation.CONTENT && hasBanner
            TRY_AGAIN -> presentation == HomePresentation.UNREACHABLE || presentation == HomePresentation.EMPTY
            CHANGE_SERVER -> presentation == HomePresentation.UNREACHABLE
            WATCH_SAVED -> presentation == HomePresentation.UNREACHABLE && hasSaved
            BROWSE, SEARCH -> presentation == HomePresentation.EMPTY
            else -> parseCard(key)?.let { (rowKey, itemId) ->
                presentation == HomePresentation.CONTENT &&
                    sections.any { it.key == rowKey && it.row.items.any { item -> item.id == itemId } }
            } ?: false
        }
    }

    /**
     * [saved] when it is still there. A card that left gives way to the one
     * that took its place in the row, then to the row that took the row's
     * place, then to where Home starts.
     */
    fun resolve(saved: String?, scene: Scene, rowIndex: Int, cardIndex: Int): String? {
        if (saved == null) return scene.entry
        if (saved in scene) return saved
        val rowKey = parseCard(saved)?.first ?: return scene.entry
        if (scene.presentation != HomePresentation.CONTENT) return scene.entry
        scene.sections.firstOrNull { it.key == rowKey }?.let { section ->
            val item = section.row.items[cardIndex.coerceIn(section.row.items.indices)]
            return card(section.key, item.id)
        }
        val section = scene.sections.getOrNull(rowIndex.coerceIn(0, maxOf(0, scene.sections.lastIndex)))
            ?: return scene.entry
        return card(section.key, section.row.items.first().id)
    }
}

/** What Home remembers while another screen covers it. */
@Stable
class HomeMemory {
    /** The billboard's current slide. */
    var heroId: String? = null

    /** Where the last focused card stood, for when it is gone. */
    var rowIndex = 0
    var cardIndex = 0

    /** Try Again took the starting focus; a later tab switch must not again. */
    var panelClaimed = false

    /** Focus is on one of Home's own controls. */
    var contentFocused by mutableStateOf(false)

    /** A billboard button has focus. */
    var heroFocused by mutableStateOf(false)

    /** Takes Down from the tab bar; null while Home has nothing to focus. */
    var fromBar: (() -> Unit)? = null

    fun enterFromBar(): Boolean = fromBar?.also { it() } != null

    fun reset() {
        heroId = null
        panelClaimed = false
        rowIndex = 0
        cardIndex = 0
    }
}
