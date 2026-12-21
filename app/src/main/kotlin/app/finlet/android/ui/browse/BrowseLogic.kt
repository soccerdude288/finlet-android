package app.finlet.android.ui.browse

/** What Browse shows: "couldn't ask the server" and "nothing there" never share copy. */
internal enum class BrowsePresentation {
    LOADING, FAILED, EMPTY, CONTENT;

    companion object {
        fun resolve(isBare: Boolean, offline: Boolean, serverAnswered: Boolean, busy: Boolean): BrowsePresentation =
            when {
                !isBare -> CONTENT
                // Stays up while Try again runs, so its button keeps the focus.
                !offline && !serverAnswered -> FAILED
                busy -> LOADING
                else -> EMPTY
            }
    }
}
