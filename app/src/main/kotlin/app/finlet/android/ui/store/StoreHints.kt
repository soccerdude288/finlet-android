package app.finlet.android.ui.store

import app.finlet.core.store.StoreMode

/** One thing the remote does in the store, as the hint bar says it. */
internal enum class StoreHint(val mode: StoreMode, val key: String, val label: String) {
    WALK(StoreMode.WALK, "▲ ▼", "Walk"),
    TURN(StoreMode.WALK, "◀ ▶", "Turn"),
    LOOK(StoreMode.WALK, "OK", "Look closer"),
    SECTIONS(StoreMode.WALK, "Hold OK", "Sections"),
    MOVE(StoreMode.BROWSE, "▲ ▼ ◀ ▶", "Move"),
    PICK_UP(StoreMode.BROWSE, "OK", "Pick up"),
    STEP_BACK(StoreMode.BROWSE, "Back", "Walk"),
    TURN_OVER(StoreMode.INSPECT, "◀ ▶", "Turn it over"),
    PUT_BACK(StoreMode.INSPECT, "Back", "Put it back"),
}

/**
 * Which hints are still shown. Each goes once its key has been used [ENOUGH]
 * times on this TV, so the bar empties itself and a newcomer's first visit has
 * all of it.
 */
internal data class StoreHints(
    val learned: Set<StoreHint> = emptySet(),
    private val uses: Map<StoreHint, Int> = emptyMap(),
) {
    fun shown(mode: StoreMode): List<StoreHint> = StoreHint.entries.filter { it.mode == mode && it !in learned }

    fun used(hint: StoreHint): StoreHints {
        if (hint in learned) return this
        val n = (uses[hint] ?: 0) + 1
        return if (n >= ENOUGH) copy(learned = learned + hint, uses = uses - hint) else copy(uses = uses + (hint to n))
    }

    fun format(): String = StoreHint.entries.filter { it in learned }.joinToString(",") { it.name }

    companion object {
        const val ENOUGH = 3

        fun parse(text: String?): StoreHints {
            val names = text.orEmpty().split(',').toSet()
            return StoreHints(StoreHint.entries.filterTo(HashSet()) { it.name in names })
        }
    }
}
