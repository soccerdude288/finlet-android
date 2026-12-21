package app.finlet.android.ui.store

import android.app.ActivityManager
import android.content.Context

/** Can this device draw the Video Store? */
enum class StoreAvailability(
    /** Under the switch in Settings; null when there is nothing to explain. */
    val reason: String?,
) {
    AVAILABLE(null),
    NO_GRAPHICS("This TV's graphics are too old for it"),
    ;

    companion object {
        private const val GLES_3_0 = 0x30000

        fun of(context: Context): StoreAvailability {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            return ofGles(manager?.deviceConfigurationInfo?.reqGlEsVersion ?: 0)
        }

        fun ofGles(version: Int): StoreAvailability = if (version >= GLES_3_0) AVAILABLE else NO_GRAPHICS
    }
}

/** The Settings row: "Video store (3D)". */
data class VideoStoreSetting(
    val enabled: Boolean,
    val availability: StoreAvailability,
    val onSet: (Boolean) -> Unit,
) {
    val available: Boolean get() = availability == StoreAvailability.AVAILABLE

    companion object {
        const val TITLE = "Video store (3D)"
        const val SUBTITLE = "Walk the aisles of a little shop stocked with your library. Opens from Home."
    }
}
