package app.finlet.android

import kotlinx.coroutines.flow.MutableStateFlow

/** A person or studio page to open; Detail sets it, the Grid side renders it. */
data class DiscoveryTarget(val kind: Kind, val id: String, val name: String) {
    enum class Kind { PERSON, STUDIO }
}

object DiscoveryNav {
    val target = MutableStateFlow<DiscoveryTarget?>(null)
}
