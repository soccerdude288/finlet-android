package app.finlet.android.search

import app.finlet.android.AppViewModel
import app.finlet.android.DiscoveryNav
import app.finlet.android.DiscoveryTarget
import app.finlet.core.jellyfin.JellyfinItemType
import app.finlet.core.jellyfin.MediaItem

/** Whose search it is now; null with nobody signed in. */
fun AppViewModel.searchOwner(): SearchOwner? {
    val profile = session.profile.value ?: return null
    return SearchOwner(
        serverId = session.activeServerId.value ?: return null,
        profileId = profile.id,
        grownUp = profile.isGrownUp,
        rating = if (profile.isGrownUp) null else kidRatings.value[profile.id],
    )
}

/** A person result's page. Kids get no people, so no way to one either. */
fun AppViewModel.openPersonResult(person: MediaItem) {
    if (session.profile.value?.isGrownUp != true || person.type != JellyfinItemType.PERSON) return
    DiscoveryNav.target.value = DiscoveryTarget(DiscoveryTarget.Kind.PERSON, person.id, person.name)
}
