package app.finlet.android.ui.detail

import android.content.Context
import android.content.Intent
import android.net.Uri
import app.finlet.core.library.YouTubeLinks

/**
 * The YouTube app hand-off. Only YouTube's own packages are asked, never a
 * browser, and the id was validated before it goes into the address. The
 * packages are in the manifest's `<queries>`, or Android 11+ hides them.
 */
internal object YouTubeApp {
    private val PACKAGES = listOf("com.google.android.youtube.tv", "com.google.android.youtube")

    /** An intent that opens [videoId] in an installed YouTube app, or null. */
    fun intent(context: Context, videoId: String): Intent? {
        if (!YouTubeLinks.isPlausibleId(videoId)) return null
        return PACKAGES.firstNotNullOfOrNull { name ->
            Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$videoId"))
                .setPackage(name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .takeIf { context.packageManager.resolveActivity(it, 0) != null }
        }
    }
}
