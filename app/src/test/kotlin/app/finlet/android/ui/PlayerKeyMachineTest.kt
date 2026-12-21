package app.finlet.android.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerKeyMachineTest {
    private val machine = PlayerKeyMachine()

    private fun down(key: RemoteKey, surface: PlayerSurface, repeat: Int = 0, seekBar: Boolean = false, scrubbing: Boolean = false) =
        machine.onKey(key, true, repeat, PlayerKeyState(surface, seekBar, scrubbing))

    private fun up(key: RemoteKey, surface: PlayerSurface) =
        machine.onKey(key, false, 0, PlayerKeyState(surface))

    /** The Sony bug: down pauses and moves focus to Pause, up clicked it and resumed. */
    @Test fun okOnBareVideoTogglesOnceHoweverLongItIsHeld() {
        assertEquals(KeyOutcome.ToggleAndShow, down(RemoteKey.OK, PlayerSurface.BARE))
        assertEquals(KeyOutcome.Swallow, down(RemoteKey.OK, PlayerSurface.CONTROLS, repeat = 1))
        assertEquals(KeyOutcome.Swallow, down(RemoteKey.OK, PlayerSurface.CONTROLS, repeat = 2))
        assertEquals(KeyOutcome.Swallow, up(RemoteKey.OK, PlayerSurface.CONTROLS))
        // The next press belongs to the focused button.
        assertEquals(KeyOutcome.Pass, down(RemoteKey.OK, PlayerSurface.CONTROLS))
        assertEquals(KeyOutcome.Pass, up(RemoteKey.OK, PlayerSurface.CONTROLS))
    }

    /** Same press, but the surface had already hidden again by key-up. */
    @Test fun anOwnedPressStaysOwnedWhateverIsUpAtRelease() {
        down(RemoteKey.OK, PlayerSurface.BARE)
        assertEquals(KeyOutcome.Swallow, up(RemoteKey.OK, PlayerSurface.BARE))
    }

    @Test fun aPanelAppearingUnderAHeldOkIsNotClicked() {
        for (panel in listOf(PlayerSurface.UP_NEXT, PlayerSurface.BEDTIME, PlayerSurface.TROUBLE, PlayerSurface.OPTIONS)) {
            assertEquals(KeyOutcome.Pass, down(RemoteKey.OK, PlayerSurface.CONTROLS))
            assertEquals(KeyOutcome.Swallow, down(RemoteKey.OK, panel, repeat = 1))
            assertEquals(KeyOutcome.Swallow, up(RemoteKey.OK, panel))
        }
    }

    @Test fun theSkipButtonAppearingUnderAHeldOkIsNotClicked() {
        down(RemoteKey.OK, PlayerSurface.BARE)
        assertEquals(KeyOutcome.Swallow, up(RemoteKey.OK, PlayerSurface.SKIP_PILL))
        assertEquals(KeyOutcome.Pass, down(RemoteKey.OK, PlayerSurface.SKIP_PILL))
        assertEquals(KeyOutcome.Pass, up(RemoteKey.OK, PlayerSurface.SKIP_PILL))
    }

    /** The OK that opened the player: its release, or its repeats, land here. */
    @Test fun aPressThatBeganBeforeThePlayerIsIgnored() {
        assertEquals(KeyOutcome.Swallow, down(RemoteKey.OK, PlayerSurface.CONTROLS, repeat = 3))
        assertEquals(KeyOutcome.Swallow, up(RemoteKey.OK, PlayerSurface.CONTROLS))
        assertEquals(KeyOutcome.Swallow, down(RemoteKey.RIGHT, PlayerSurface.CONTROLS, repeat = 5))
    }

    @Test fun holdingRightFromBareVideoKeepsScrubbing() {
        assertEquals(KeyOutcome.Scrub(1, false), down(RemoteKey.RIGHT, PlayerSurface.BARE))
        // Focus is on its way to the seek bar; the hold does not wander off.
        assertEquals(KeyOutcome.Scrub(1, true), down(RemoteKey.RIGHT, PlayerSurface.CONTROLS, repeat = 1))
        assertEquals(KeyOutcome.Swallow, up(RemoteKey.RIGHT, PlayerSurface.CONTROLS))
        assertEquals(KeyOutcome.Scrub(-1, false), down(RemoteKey.LEFT, PlayerSurface.SKIP_PILL))
    }

    @Test fun aScrubHoldStopsWhenAPanelComesUp() {
        down(RemoteKey.RIGHT, PlayerSurface.BARE)
        assertEquals(KeyOutcome.Swallow, down(RemoteKey.RIGHT, PlayerSurface.UP_NEXT, repeat = 1))
    }

    @Test fun arrowsNavigateTheControlsAndScrubOnlyOnTheSeekBar() {
        assertEquals(KeyOutcome.Pass, down(RemoteKey.LEFT, PlayerSurface.CONTROLS))
        assertEquals(KeyOutcome.Scrub(-1, false), down(RemoteKey.LEFT, PlayerSurface.CONTROLS, seekBar = true))
        assertEquals(KeyOutcome.Pass, down(RemoteKey.DOWN, PlayerSurface.CONTROLS, seekBar = true))
    }

    /** Holding Down to raise the controls must not also run focus through them. */
    @Test fun showingTheControlsOwnsThePress() {
        assertEquals(KeyOutcome.ShowControls, down(RemoteKey.DOWN, PlayerSurface.BARE))
        assertEquals(KeyOutcome.Swallow, down(RemoteKey.DOWN, PlayerSurface.CONTROLS, repeat = 1))
        assertEquals(KeyOutcome.Swallow, up(RemoteKey.DOWN, PlayerSurface.CONTROLS))
    }

    @Test fun okOnTheSeekBarCommitsAScrubElseToggles() {
        assertEquals(KeyOutcome.CommitScrub, down(RemoteKey.OK, PlayerSurface.CONTROLS, seekBar = true, scrubbing = true))
        assertEquals(KeyOutcome.Swallow, up(RemoteKey.OK, PlayerSurface.CONTROLS))
        assertEquals(
            KeyOutcome.PlayPause(PlayerRemoteKeys.Action.Toggle),
            down(RemoteKey.OK, PlayerSurface.CONTROLS, seekBar = true),
        )
    }

    @Test fun mediaKeysActOnceEverywhereAndRetryABrokenPlayer() {
        assertEquals(KeyOutcome.PlayPause(PlayerRemoteKeys.Action.Toggle), down(RemoteKey.PLAY_PAUSE, PlayerSurface.OPTIONS))
        assertEquals(KeyOutcome.Swallow, down(RemoteKey.PLAY_PAUSE, PlayerSurface.OPTIONS, repeat = 1))
        assertEquals(KeyOutcome.Swallow, up(RemoteKey.PLAY_PAUSE, PlayerSurface.OPTIONS))
        assertEquals(KeyOutcome.PlayPause(PlayerRemoteKeys.Action.Play), down(RemoteKey.PLAY, PlayerSurface.BEDTIME))
        assertEquals(KeyOutcome.Retry, down(RemoteKey.PLAY, PlayerSurface.TROUBLE))
        assertEquals(KeyOutcome.Retry, down(RemoteKey.PLAY_PAUSE, PlayerSurface.TROUBLE))
        assertEquals(KeyOutcome.Swallow, down(RemoteKey.PAUSE, PlayerSurface.TROUBLE))
    }

    @Test fun playPauseBehindUpNextIsForTheCreditsOnly() {
        val credits = PlayerKeyState(PlayerSurface.UP_NEXT, creditsPlaying = true)
        assertEquals(
            KeyOutcome.PlayPause(PlayerRemoteKeys.Action.Toggle),
            machine.onKey(RemoteKey.PLAY_PAUSE, true, 0, credits),
        )
        assertEquals(KeyOutcome.Swallow, down(RemoteKey.PLAY_PAUSE, PlayerSurface.UP_NEXT))
    }

    @Test fun transportKeysDoNothingWhileAnotherTitleStarts() {
        for (key in listOf(RemoteKey.OK, RemoteKey.LEFT, RemoteKey.DOWN, RemoteKey.PLAY_PAUSE, RemoteKey.NEXT)) {
            assertEquals(key.name, KeyOutcome.Swallow, down(key, PlayerSurface.HAND_OFF))
            up(key, PlayerSurface.HAND_OFF)
        }
    }

    @Test fun nextAndFastForward() {
        assertEquals(KeyOutcome.NextEpisode, down(RemoteKey.NEXT, PlayerSurface.BARE))
        assertEquals(KeyOutcome.NextEpisode, down(RemoteKey.NEXT, PlayerSurface.UP_NEXT))
        assertEquals(KeyOutcome.Swallow, down(RemoteKey.NEXT, PlayerSurface.BEDTIME))
        assertEquals(KeyOutcome.Scrub(1, false), down(RemoteKey.FAST_FORWARD, PlayerSurface.BARE))
        assertEquals(KeyOutcome.Scrub(-1, false), down(RemoteKey.REWIND, PlayerSurface.CONTROLS))
        assertEquals(KeyOutcome.Swallow, down(RemoteKey.REWIND, PlayerSurface.EPISODES))
    }

    @Test fun otherKeysAreLeftAlone() {
        assertEquals(KeyOutcome.Pass, down(RemoteKey.OTHER, PlayerSurface.BARE))
        assertEquals(KeyOutcome.Pass, up(RemoteKey.OTHER, PlayerSurface.BARE))
    }
}

/** Port of the Menu half of `FinletTVPlayerBehaviourTests` (UX-01). */
class PlayerBackTest {
    private fun resolve(
        panel: Boolean = false,
        bar: Boolean,
        playing: Boolean,
        launchFlash: Boolean = false,
        scrubbing: Boolean = false,
    ) = PlayerBack.resolve(panel, bar, playing, launchFlash, scrubbing)

    @Test fun backClosesAPanelFirst() {
        assertEquals(PlayerBack.CLOSE_PANEL, resolve(panel = true, bar = true, playing = true))
        assertEquals(PlayerBack.CLOSE_PANEL, resolve(panel = true, bar = false, playing = false))
        assertEquals(PlayerBack.CLOSE_PANEL, resolve(panel = true, bar = true, playing = true, scrubbing = true))
    }

    @Test fun backHidesVisibleControlsWhilePaused() {
        assertEquals(PlayerBack.HIDE_CONTROLS, resolve(bar = true, playing = false))
        assertEquals(PlayerBack.HIDE_CONTROLS, resolve(bar = true, playing = false, launchFlash = true))
    }

    @Test fun backHidesControlsTheViewerRaisedWhilePlaying() {
        assertEquals(PlayerBack.HIDE_CONTROLS, resolve(bar = true, playing = true))
    }

    @Test fun backDuringTheLaunchFlashLeaves() {
        assertEquals(PlayerBack.LEAVE, resolve(bar = true, playing = true, launchFlash = true))
    }

    @Test fun backWithNothingUpLeaves() {
        assertEquals(PlayerBack.LEAVE, resolve(bar = false, playing = true))
        assertEquals(PlayerBack.LEAVE, resolve(bar = false, playing = false))
    }

    @Test fun backDropsAPendingScrubBeforeHidingAnything() {
        assertEquals(PlayerBack.CANCEL_SCRUB, resolve(bar = true, playing = true, scrubbing = true))
    }
}
