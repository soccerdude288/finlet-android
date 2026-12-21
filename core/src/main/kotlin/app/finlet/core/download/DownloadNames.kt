package app.finlet.core.download

import app.finlet.core.jellyfin.ImageKind
import java.security.MessageDigest
import java.util.Locale

/**
 * Every file name of a save. Nothing a server sends becomes part of a path:
 * folders are named by a hash, extensions come from a fixed list, and a name
 * read back from disk is checked before it is used.
 */
object DownloadNames {
    const val PARTIAL = "video.part"
    const val SUBTITLE_PREFIX = "sub-"

    private val extensions = setOf("mp4", "m4v", "mov", "mkv", "webm", "ts", "m2ts", "avi")
    private val subtitleFormats = setOf("srt", "vtt", "ass")
    private val safeName = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}(\\.[a-z0-9]{1,5})?")

    /** A new folder for one request; [salt] makes a re-save a different one. */
    fun folder(serverId: String, itemId: String, salt: Long): String =
        "v" + digest("$serverId\u0000$itemId") + "-" + java.lang.Long.toString(salt and Long.MAX_VALUE, 36)

    fun groupFolder(serverId: String, groupId: String, salt: Long): String =
        "g" + folder(serverId, groupId, salt).drop(1)

    /** An unknown container is kept playable-by-sniffing under a neutral name. */
    fun extension(container: String?): String =
        container?.lowercase(Locale.ROOT)?.takeIf { it in extensions } ?: "bin"

    fun video(container: String?): String = "video." + extension(container)

    fun artwork(kind: ImageKind): String = "art-" + kind.name.lowercase(Locale.ROOT)

    fun subtitle(index: Int, format: String): String? =
        if (format in subtitleFormats && index >= 0) "$SUBTITLE_PREFIX$index.$format" else null

    /** [name] if it is a plain name this app could have made, else null. */
    fun checked(name: String?): String? = name?.takeIf(safeName::matches)

    private fun digest(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray())
            .take(10).joinToString("") { String.format(Locale.ROOT, "%02x", it) }
}
