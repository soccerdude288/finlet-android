package app.finlet.android.ui.avatar

import app.finlet.android.data.JellyfinApi
import app.finlet.core.avatar.AvatarArt
import app.finlet.core.avatar.AvatarCatalog
import app.finlet.core.avatar.AvatarIcon
import app.finlet.core.avatar.AvatarSelection
import app.finlet.core.jellyfin.JellyfinUser
import app.finlet.core.persistence.PersistenceKeys
import app.finlet.core.persistence.PersistenceStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer

/** Whose `DisplayPreferences` bag, and the token that may read or write it. */
data class AvatarCredentials(val userId: String, val token: String)

/**
 * Matches Swift `AppStore.avatarCredentials(for:)`:
 * - the signed-in user: the active session's token;
 * - another profile with a token stored on this device: that token
 *   (a kid's token is refused on anyone else's bag, but accepted on its own);
 * - otherwise, an admin session can reach any user's bag;
 * - otherwise `null`: the pick stays local until that profile next signs in.
 *
 * Always the actual token, never "whatever is active": a write outlives the
 * screen that started it, and the next profile's token must not carry it.
 */
fun resolveAvatarCredentials(
    targetUserId: String,
    activeProfile: JellyfinUser?,
    activeToken: String?,
    activeServerId: String?,
    tokenForUser: (serverId: String, userId: String) -> String?,
): AvatarCredentials? {
    val active = activeToken?.takeIf { it.isNotEmpty() }
    if (targetUserId == activeProfile?.id) return active?.let { AvatarCredentials(targetUserId, it) }
    val stored = activeServerId?.let { tokenForUser(it, targetUserId) }
    if (!stored.isNullOrEmpty()) return AvatarCredentials(targetUserId, stored)
    if (active != null && activeProfile?.policy?.isAdministrator == true) {
        return AvatarCredentials(targetUserId, active)
    }
    return null
}

/**
 * Owns avatar selections (`avatarIconIds` + `avatarCharacters`) persisted in
 * [PersistenceStore] and mirrored through Jellyfin `DisplayPreferences`
 * (`avatarId` + `avatarEmoji` in one POST).
 * The one copy of them: main thread only.
 */
class AvatarRepository(
    private val api: JellyfinApi,
    private val persistence: PersistenceStore,
    catalog: () -> AvatarCatalog,
    private val imageAvailable: (String) -> Boolean = AvatarAssets::isAvailable,
    private val tokenForUser: (serverId: String, userId: String) -> String?,
) {
    val catalog: AvatarCatalog by lazy(LazyThreadSafetyMode.NONE) { catalog() }

    private val mapSerializer = MapSerializer(String.serializer(), String.serializer())
    private val setSerializer = SetSerializer(String.serializer())

    private val characters = MutableStateFlow(
        persistence.load(PersistenceKeys.AVATAR_CHARACTERS, mapSerializer) ?: emptyMap(),
    )
    val avatarCharacters: StateFlow<Map<String, String>> = characters.asStateFlow()

    private val iconIds = MutableStateFlow(
        persistence.load(PersistenceKeys.AVATAR_ICON_IDS, mapSerializer) ?: emptyMap(),
    )
    val avatarIconIds: StateFlow<Map<String, String>> = iconIds.asStateFlow()

    /** Profiles whose newest pick the server hasn't taken: theirs goes up, not down. */
    private var unsent: Set<String> =
        persistence.load(PersistenceKeys.AVATAR_UNSENT, setSerializer) ?: emptySet()

    /** Bumped per pick, so an answer asked for before one can't undo it. */
    private val picks = mutableMapOf<String, Int>()

    fun selectionFor(
        userId: String?,
        characters: Map<String, String> = this.characters.value,
        iconIds: Map<String, String> = this.iconIds.value,
    ): AvatarSelection? {
        if (userId == null) return null
        return catalog.resolve(iconId = iconIds[userId], emoji = characters[userId])
    }

    fun artFor(
        userId: String?,
        characters: Map<String, String> = this.characters.value,
        iconIds: Map<String, String> = this.iconIds.value,
    ): AvatarArt? {
        val selection = selectionFor(userId, characters, iconIds) ?: return null
        return catalog.art(selection, imageAvailable)
    }

    fun pickerCollections() = catalog.pickerCollections(imageAvailable)

    /**
     * Picks a catalog icon: local at once, then both keys to the server in one
     * POST. [onUnsent] when the server didn't take it; it is sent again at the
     * next [syncAllFromServer] that can reach that profile's bag.
     */
    fun pickIcon(
        icon: AvatarIcon,
        userId: String,
        activeProfile: JellyfinUser?,
        activeServerId: String?,
        scope: CoroutineScope,
        onUnsent: () -> Unit = {},
    ) {
        picks[userId] = (picks[userId] ?: 0) + 1
        setUnsent(userId, true)
        updateLocal(userId = userId, iconId = icon.id, emoji = icon.emoji)
        val credentials = credentials(userId, activeProfile, activeServerId) ?: return onUnsent()
        // Undispatched: the client settles where it goes before this returns,
        // and quick picks reach it in order.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (!send(credentials)) onUnsent()
        }
    }

    /**
     * Merges one profile's server `CustomPrefs` bag. Missing/blank `avatarEmoji`
     * means no server pick, leaving any local pick intact.
     */
    fun applyServerAvatar(prefs: Map<String, String>, userId: String) {
        val emoji = prefs[AvatarCatalog.EMOJI_PREF_KEY]
        if (emoji.isNullOrEmpty()) return
        val iconId = prefs[AvatarCatalog.ID_PREF_KEY]?.takeIf { it.isNotEmpty() }
        if (characters.value[userId] == emoji && iconIds.value[userId] == iconId) return
        updateLocal(userId = userId, iconId = iconId, emoji = emoji)
    }

    /**
     * Concurrently pulls server-stored avatars for the signed-in profile plus
     * every profile with a stored token (or admin access), and sends up the
     * picks that never got through. Best-effort, online-only.
     */
    suspend fun syncAllFromServer(
        activeProfile: JellyfinUser?,
        users: List<JellyfinUser>,
        activeServerId: String?,
        offline: Boolean,
    ) {
        if (offline) return
        val targets = (listOfNotNull(activeProfile?.id) + users.map { it.id }).distinct()
            .mapNotNull { credentials(it, activeProfile, activeServerId) }
        coroutineScope {
            targets.map { credentials ->
                async {
                    val id = credentials.userId
                    if (id in unsent) {
                        send(credentials)
                        return@async
                    }
                    val pick = picks[id]
                    val prefs = try {
                        api.customPrefs(userId = id, token = credentials.token)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        return@async
                    }
                    if (picks[id] == pick && id !in unsent) applyServerAvatar(prefs, id)
                }
            }.awaitAll()
        }
    }

    private fun credentials(userId: String, activeProfile: JellyfinUser?, activeServerId: String?) =
        resolveAvatarCredentials(userId, activeProfile, api.accessToken, activeServerId, tokenForUser)

    /** Sends the profile's current pick. False when the server didn't take it. */
    private suspend fun send(credentials: AvatarCredentials): Boolean {
        val id = credentials.userId
        val pick = picks[id]
        val values = linkedMapOf(
            AvatarCatalog.ID_PREF_KEY to iconIds.value[id],
            AvatarCatalog.EMOJI_PREF_KEY to (characters.value[id] ?: return true),
        )
        try {
            api.setCustomPrefs(values, userId = id, token = credentials.token)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
        if (picks[id] == pick) setUnsent(id, false)
        return true
    }

    private fun setUnsent(userId: String, waiting: Boolean) {
        val next = if (waiting) unsent + userId else unsent - userId
        if (next == unsent) return
        unsent = next
        persistence.save(PersistenceKeys.AVATAR_UNSENT, setSerializer, next)
    }

    private fun updateLocal(userId: String, iconId: String?, emoji: String) {
        characters.value += userId to emoji
        iconIds.value = if (iconId != null) iconIds.value + (userId to iconId) else iconIds.value - userId
        persistence.save(PersistenceKeys.AVATAR_CHARACTERS, mapSerializer, characters.value)
        persistence.save(PersistenceKeys.AVATAR_ICON_IDS, mapSerializer, iconIds.value)
    }
}
