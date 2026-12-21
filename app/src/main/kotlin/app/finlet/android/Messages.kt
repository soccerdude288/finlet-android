package app.finlet.android

/** The message [error] is for the screen to say; a failed load is Home's own. */
internal fun messageToShow(error: String?): String? = error?.takeUnless { it.startsWith(HomeStatus.LOAD_FAILED) }

/** [message] has been shown: drop it, so the same failure can be shown again. */
fun AppViewModel.messageShown(message: String) {
    if (messageToShow(message) != null) error.compareAndSet(message, null)
}
