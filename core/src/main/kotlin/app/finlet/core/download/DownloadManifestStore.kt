package app.finlet.core.download

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Everything the manifest says, and how far it may be believed. */
data class DownloadManifest(
    val records: List<DownloadRecord> = emptyList(),
    val groups: List<SavedGroup> = emptyList(),
    /**
     * False when anything on disk may belong to an entry that could not be
     * read: what no record names must not be cleaned up on that word.
     */
    val trusted: Boolean = true,
    /** False when the file holds more than was read: it is set aside before another is written. */
    val intact: Boolean = trusted,
)

interface DownloadStore {
    fun load(): DownloadManifest
    fun save(records: Collection<DownloadRecord>, groups: Collection<SavedGroup>)

    /**
     * Moves a manifest that wasn't read whole out of the way, so saving can't
     * write over it, and remembers that there was one. False = not done: don't save.
     */
    fun setAside(): Boolean = true

    /** Everything was deliberately cleared: what was set aside goes too. */
    fun forgetSetAside() = Unit

    /**
     * True when the manifest as it is on disk names every folder there is, so
     * that no film hangs on what was set aside; that goes then.
     */
    fun settle(): Boolean = false
}

/**
 * The manifest, one JSON file written through a temporary one. Port of
 * DownloadManifestStore.swift, with records in a list because they are keyed
 * by server AND item here.
 */
class DownloadManifestStore(val directory: File) : DownloadStore {

    val manifestFile: File get() = File(directory, "manifest.json")

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    }

    @Serializable
    private data class Wire(
        val version: Int = 1,
        val records: List<DownloadRecord>,
        val groups: List<SavedGroup>,
    )

    init {
        directory.mkdirs()
    }

    private class Read(val records: List<DownloadRecord>, val groups: List<SavedGroup>, val whole: Boolean)

    /**
     * Never an error: what can be read is kept, entry by entry, and anything
     * short of a whole manifest is not trusted. Nor is one that comes after a
     * loss: some folder here may be a film only a manifest set aside names.
     */
    override fun load(): DownloadManifest {
        val aside = asideFiles()
        val missing = !manifestFile.exists()
        if (missing && aside.isEmpty()) return DownloadManifest(trusted = !hasFolders())
        val main = if (missing) Read(emptyList(), emptyList(), whole = true) else read(manifestFile)
        // Not the queue: what was deleted since must not start saving again.
        val found = aside.map(::read)
        return DownloadManifest(
            records = (main.records + found.flatMap { it.records }.filter { it.phase == DownloadPhase.DONE }).distinctBy { it.key },
            groups = (main.groups + found.flatMap { it.groups }).distinctBy { it.key },
            trusted = main.whole && aside.isEmpty(),
            intact = main.whole,
        )
    }

    private fun read(file: File): Read {
        val text = try {
            file.readText()
        } catch (_: IOException) {
            return Read(emptyList(), emptyList(), whole = false)
        }
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject
        val rawRecords = root?.let { it["records"] as? JsonArray } ?: salvage(text, "records").takeIf { root == null }
        val rawGroups = root?.let { it["groups"] as? JsonArray } ?: salvage(text, "groups").takeIf { root == null }
        val records = entries(rawRecords, DownloadRecord.serializer())
            .filter { DownloadNames.checked(it.folder) != null }.distinctBy { it.key }
        val groups = entries(rawGroups, SavedGroup.serializer())
            .filter { DownloadNames.checked(it.folder) != null }.distinctBy { it.key }
        val whole = root != null && records.size == rawRecords?.size && groups.size == rawGroups?.size
        return Read(records, groups, whole)
    }

    private fun <T> entries(elements: List<JsonElement>?, serializer: KSerializer<T>): List<T> =
        elements.orEmpty().mapNotNull { runCatching { json.decodeFromJsonElement(serializer, it) }.getOrNull() }

    /** The complete entries of the list [name] in a file that was cut off. */
    private fun salvage(text: String, name: String): List<JsonElement> {
        val found = mutableListOf<JsonElement>()
        var at = (Regex("\"$name\"\\s*:\\s*\\[").find(text) ?: return found).range.last + 1
        var depth = 0
        var begun = 0
        var inString = false
        while (at < text.length) {
            val c = text[at]
            when {
                inString && c == '\\' -> at++
                c == '"' -> inString = !inString
                inString -> Unit
                c == '{' -> if (depth++ == 0) begun = at
                c == '}' -> if (--depth == 0) {
                    runCatching { json.parseToJsonElement(text.substring(begun, at + 1)) }.getOrNull()?.let { found += it }
                }
                c == ']' && depth <= 0 -> return found
            }
            at++
        }
        return found
    }

    private fun hasFolders(): Boolean = directory.listFiles()?.any { it.isDirectory } == true

    private fun asideFiles(): List<File> =
        directory.listFiles { file -> file.name.startsWith(ASIDE) }.orEmpty().sortedByDescending { it.name }

    override fun setAside(): Boolean {
        val target = generateSequence(1) { it + 1 }.map { File(directory, "$ASIDE%04d.json".format(Locale.ROOT, it)) }
            .first { !it.exists() }
        // With no manifest to move, an empty one says that there should have been.
        return runCatching { if (manifestFile.exists()) manifestFile.renameTo(target) else target.createNewFile() }
            .getOrDefault(false)
    }

    override fun forgetSetAside() = asideFiles().forEach { it.deleteRecursively() }

    override fun settle(): Boolean {
        if (!manifestFile.exists()) return false
        val main = read(manifestFile)
        if (!main.whole) return false
        val named = main.records.mapTo(HashSet()) { it.folder } + main.groups.map { it.folder }
        // Null = the disk wouldn't say.
        val folders = directory.listFiles { file -> file.isDirectory } ?: return false
        if (folders.any { it.name !in named }) return false
        forgetSetAside()
        return true
    }

    override fun save(records: Collection<DownloadRecord>, groups: Collection<SavedGroup>) {
        val tmp = File(directory, "manifest.json.tmp")
        runCatching {
            directory.mkdirs()
            FileOutputStream(tmp).use {
                it.write(json.encodeToString(Wire.serializer(), Wire(1, records.toList(), groups.toList())).encodeToByteArray())
                it.fd.sync()
            }
            if (!tmp.renameTo(manifestFile)) tmp.delete()
        }
    }

    private companion object {
        const val ASIDE = "manifest-aside-"
    }
}
