package app.finlet.core.playback

/**
 * Whether a saved position is worth resuming: more than 5 s in and short of
 * the 95 % finished mark. The player's start position and every "Resume"
 * label read this one rule, so the button can't promise what Play won't do.
 */
object ResumeRule {
    const val MIN_SECONDS = 5.0
    const val FINISHED_FRACTION = 0.95

    /** [durationSeconds] 0 = unknown length, which only the floor can judge. */
    fun resumes(positionSeconds: Double, durationSeconds: Double): Boolean =
        positionSeconds > MIN_SECONDS &&
            (durationSeconds <= 0 || positionSeconds / durationSeconds < FINISHED_FRACTION)
}
