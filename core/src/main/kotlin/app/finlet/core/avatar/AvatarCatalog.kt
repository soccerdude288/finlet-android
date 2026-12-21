package app.finlet.core.avatar

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class AvatarCollectionArt {
    @SerialName("emoji")
    EMOJI,

    @SerialName("image")
    IMAGE,
}

@Serializable
data class AvatarIcon(
    val id: String,
    val name: String,
    val emoji: String,
    val subject: String? = null,
    val hidden: Boolean? = null,
)

@Serializable
data class AvatarCollection(
    val id: String,
    val name: String,
    val art: AvatarCollectionArt,
    val style: String? = null,
    val hidden: Boolean? = null,
    val icons: List<AvatarIcon>,
)

data class AvatarSelection(
    val iconId: String?,
    val emoji: String,
)

sealed interface AvatarArt {
    data class Image(val assetName: String, val name: String) : AvatarArt
    data class Emoji(val emoji: String) : AvatarArt
}

/**
 * Shared avatar catalog and DisplayPreferences read/staleness rules
 * (port of MovieTime/Core/Avatars/AvatarCatalog.swift).
 */
@Serializable
data class AvatarCatalog(
    val version: Int = 1,
    val collections: List<AvatarCollection> = emptyList(),
) {
    fun icon(id: String): AvatarIcon? {
        for (collection in collections) {
            val found = collection.icons.firstOrNull { it.id == id }
            if (found != null) return found
        }
        return null
    }

    fun collection(containing: String): AvatarCollection? =
        collections.firstOrNull { col -> col.icons.any { it.id == containing } }

    /**
     * The emoji-collection icon drawn with [emoji], so a legacy `avatarEmoji`
     * pick ("🦊") maps onto the catalog ("animals.fox"). Image icons are never
     * matched because they intentionally share fallback glyphs.
     */
    fun emojiIcon(forEmoji: String): AvatarIcon? {
        val target = normalized(forEmoji)
        for (collection in collections) {
            if (collection.art != AvatarCollectionArt.EMOJI) continue
            val found = collection.icons.firstOrNull { normalized(it.emoji) == target }
            if (found != null) return found
        }
        return null
    }

    /**
     * Combines a stored icon id with the stored emoji. The emoji is the arbiter:
     * an older app that only knows `avatarEmoji` can change it without touching
     * `avatarId`, in which case the id is stale.
     */
    fun resolve(iconId: String?, emoji: String?): AvatarSelection? {
        if (emoji.isNullOrEmpty()) return null
        if (iconId.isNullOrEmpty()) {
            return AvatarSelection(iconId = emojiIcon(emoji)?.id, emoji = emoji)
        }
        val icon = icon(iconId)
            // Not in this build yet: keep the id so a newer build can draw it,
            // and fall back to the emoji meanwhile.
            ?: return AvatarSelection(iconId = iconId, emoji = emoji)
        return if (normalized(icon.emoji) == normalized(emoji)) {
            AvatarSelection(iconId = icon.id, emoji = emoji)
        } else {
            AvatarSelection(iconId = emojiIcon(emoji)?.id, emoji = emoji)
        }
    }

    /**
     * What to draw for [selection]. [imageAvailable] answers whether an asset
     * with that icon id is bundled in the app.
     */
    fun art(
        selection: AvatarSelection,
        imageAvailable: (String) -> Boolean,
    ): AvatarArt {
        val id = selection.iconId
        if (id != null) {
            val col = collection(id)
            val icon = icon(id)
            if (col != null && col.art == AvatarCollectionArt.IMAGE && imageAvailable(id) && icon != null) {
                return AvatarArt.Image(assetName = id, name = icon.name)
            }
        }
        return AvatarArt.Emoji(selection.emoji)
    }

    /**
     * What the picker offers: visible collections and icons, image icons only
     * when their art is bundled, empty collections dropped.
     */
    fun pickerCollections(imageAvailable: (String) -> Boolean): List<AvatarCollection> =
        collections.mapNotNull { collection ->
            if (collection.hidden == true) return@mapNotNull null
            val visibleIcons = collection.icons.filter { icon ->
                icon.hidden != true &&
                    (collection.art == AvatarCollectionArt.EMOJI || imageAvailable(icon.id))
            }
            if (visibleIcons.isEmpty()) return@mapNotNull null
            collection.copy(icons = visibleIcons)
        }

    /** Problems a manifest edit could introduce; empty when sound. */
    fun validationErrors(): List<String> {
        val errors = mutableListOf<String>()
        val seenCollections = mutableSetOf<String>()
        val seenIcons = mutableSetOf<String>()
        for (collection in collections) {
            if (!isSlug(collection.id)) errors += "bad collection id ${collection.id}"
            if (!seenCollections.add(collection.id)) errors += "duplicate collection ${collection.id}"
            if (collection.name.isEmpty()) errors += "${collection.id}: no name"
            if (collection.art == AvatarCollectionArt.IMAGE && collection.style.isNullOrEmpty()) {
                errors += "${collection.id}: image collection without style"
            }
            for (icon in collection.icons) {
                val parts = icon.id.split('.')
                if (parts.size != 2 || parts[0] != collection.id || !isSlug(parts[1])) {
                    errors += "bad icon id ${icon.id} in ${collection.id}"
                }
                if (!seenIcons.add(icon.id)) errors += "duplicate icon ${icon.id}"
                if (icon.name.isEmpty()) errors += "${icon.id}: no name"
                if (icon.emoji.isEmpty()) errors += "${icon.id}: no emoji"
                if (collection.art == AvatarCollectionArt.IMAGE && icon.subject.isNullOrEmpty()) {
                    errors += "${icon.id}: image icon without subject"
                }
            }
        }
        return errors
    }

    companion object {
        /** DisplayPreferences CustomPrefs key for catalog icon id. */
        const val ID_PREF_KEY = "avatarId"

        /** DisplayPreferences CustomPrefs key for fallback/legacy emoji. */
        const val EMOJI_PREF_KEY = "avatarEmoji"

        private val json = Json { ignoreUnknownKeys = true }

        fun decode(raw: String): AvatarCatalog = json.decodeFromString(serializer(), raw)

        /** Drops U+FE0F variation selector so "⭐️" and "⭐" compare equal. */
        fun normalized(emoji: String): String = emoji.filter { it != '\uFE0F' }

        fun isSlug(s: String): Boolean =
            s.isNotEmpty() && s.all { (it in 'a'..'z') || (it in '0'..'9') || it == '-' }
    }
}
