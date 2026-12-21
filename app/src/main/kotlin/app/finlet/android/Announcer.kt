package app.finlet.android

import app.finlet.core.jellyfin.MediaItem
import app.finlet.core.playback.PlaybackSpeed
import app.finlet.core.playback.SleepTimer
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Says, to TalkBack only, what a viewer who can see the screen already knows.
 * The message host speaks it and draws nothing (port of `Announce.post`).
 * Nothing is kept: what nobody was there to hear is never said later, to
 * another profile.
 */
object Announcer {
    private val said = MutableSharedFlow<String>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<String> get() = said.asSharedFlow()

    fun say(text: String) {
        if (text.isNotBlank()) said.tryEmit(text)
    }
}

/** Announces [line] in the active profile's words. */
internal fun AppViewModel.announce(line: SpokenCopy.() -> String) =
    Announcer.say(SpokenCopy(kid = session.profile.value?.isGrownUp != true).line())

/** The announcements (`Copy.swift`). */
class SpokenCopy(private val kid: Boolean) {
    val bedtime: String
        get() = if (kid) "Time for bed! Your show is paused." else "Sleep timer finished. Playback is paused."

    /** Nothing is paused once the episode is over. */
    val bedtimeEpisodeOver: String
        get() = if (kid) "Time for bed! That's the end of this one." else "Sleep timer finished. The episode has ended."

    val curfew: String
        get() = if (kid) {
            "Time to wind down — the shows are asleep right now."
        } else {
            "Playback is outside this profile's watch hours."
        }

    fun upNext(next: MediaItem, seconds: Int): String {
        val title = next.indexNumber?.let { "Episode $it, ${next.name}" } ?: next.name
        return "Up next: $title — starting in $seconds seconds"
    }

    fun sleepTimerSet(option: SleepTimer.Option): String = when (option) {
        is SleepTimer.Option.Off -> "Sleep timer off"
        is SleepTimer.Option.AfterThisEpisode ->
            if (kid) "Okay! We'll stop after this episode" else "Sleep timer set: stops after this episode"
        is SleepTimer.Option.Minutes ->
            if (kid) "Okay! We'll stop in ${option.minutes} minutes" else "Sleep timer set: ${option.minutes} minutes"
    }

    fun markedWatched(name: String): String = "$name marked watched"
    fun markedUnwatched(name: String): String = "$name marked unwatched"
    fun removedFromContinueWatching(name: String): String = "$name removed from Continue Watching"
    fun surprisePlaying(name: String): String = if (kid) "Playing $name!" else "Playing $name"

    companion object {
        const val NEEDS_INTERNET = "Needs the internet"

        /** Said and shown. */
        fun speedChanged(rate: Double): String = "Speed ${PlaybackSpeed.closest(rate).displayName}"
    }
}
