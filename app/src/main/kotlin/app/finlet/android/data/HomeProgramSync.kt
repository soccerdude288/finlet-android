package app.finlet.android.data

import app.finlet.core.library.ExistingHomeProgram
import app.finlet.core.library.HomeProgramPlan
import app.finlet.core.library.TopShelfSnapshot

internal typealias ExistingRow = ExistingHomeProgram

/** What one program row says. */
internal class HomeProgramRow(
    val item: TopShelfSnapshot.Item,
    val kind: TopShelfSnapshot.SectionKind,
    val engagementMillis: Long,
    val position: Int,
)

/** One of the TV provider's program tables, this app's rows only. Any call may throw. */
internal interface HomeProgramTable {
    /** Null when the TV has no such table. */
    fun rows(): List<ExistingRow>?
    fun insert(write: HomeProgramRow): Boolean

    /** False when the row has gone. */
    fun update(rowId: Long, write: HomeProgramRow): Boolean
    fun delete(rowId: Long)
    fun deleteAll()
}

/** What the viewer took off the home screen: item id to when they had last engaged with it. */
internal interface HomeProgramRemovals {
    fun load(): Map<String, Long>
    fun save(removed: Map<String, Long>)
}

/**
 * Makes a [HomeProgramTable] hold exactly what it should ([HomeProgramPlan]).
 * One row that fails is logged and doesn't stop the others.
 */
internal class HomeProgramSync(
    private val table: HomeProgramTable,
    private val removals: HomeProgramRemovals,
    private val log: (String, Throwable?) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** True when every row was written. [kindOf] an item it doesn't know drops the item. */
    fun show(items: List<TopShelfSnapshot.Item>, kindOf: (String) -> TopShelfSnapshot.SectionKind?): Boolean {
        val rows = try {
            table.rows()
        } catch (e: Exception) {
            log("Couldn't read the home screen's programs", e)
            // Blind, what is up can't be checked against what may be up.
            attempt("take down the programs") { table.deleteAll() }
            return false
        } ?: return true
        val removed = removals.load()
        val plan = HomeProgramPlan.make(items, rows, removed, now())
        if (plan.removed != removed) removals.save(plan.removed)
        var ok = true
        // What goes, goes first.
        for (rowId in plan.deletes) ok = attempt("delete a program") { table.delete(rowId) } && ok
        for ((rowId, write) in plan.updates) {
            val row = write.row(kindOf) ?: continue
            var found = false
            val updated = attempt("update a program") { found = table.update(rowId, row) }
            ok = (if (updated && !found) insert(row) else updated) && ok
        }
        for (write in plan.inserts) ok = insert(write.row(kindOf) ?: continue) && ok
        return ok
    }

    /** Takes everything down; what the viewer had removed stays remembered. */
    fun clear(): Boolean {
        var noTable = false
        attempt("read what was removed") {
            val rows = table.rows()
            noTable = rows == null
            if (!rows.isNullOrEmpty()) removals.save(HomeProgramPlan.noteRemoved(rows, removals.load()))
        }
        return noTable || attempt("clear the programs") { table.deleteAll() }
    }

    private fun insert(row: HomeProgramRow): Boolean {
        var inserted = false
        val ran = attempt("add a program") { inserted = table.insert(row) }
        if (ran && !inserted) log("The TV refused a program", null)
        return inserted
    }

    private fun attempt(what: String, block: () -> Unit): Boolean = try {
        block()
        true
    } catch (e: Exception) {
        log("Couldn't $what", e)
        false
    }

    private fun app.finlet.core.library.HomeProgramWrite.row(
        kindOf: (String) -> TopShelfSnapshot.SectionKind?,
    ): HomeProgramRow? = kindOf(item.id)?.let { HomeProgramRow(item, it, engagementMillis, position) }
}
