package app.finlet.android

import app.finlet.android.TestHarness.Companion.episode
import app.finlet.android.TestHarness.Companion.grownUp
import app.finlet.android.TestHarness.Companion.kid
import app.finlet.android.TestHarness.Companion.movie
import app.finlet.android.ui.upNextStateDescription
import app.finlet.core.parental.CurfewWindow
import app.finlet.core.playback.SleepTimer
import java.time.LocalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class AnnouncerTest {
    @get:Rule val temp = TemporaryFolder()

    @After fun tearDown() = Dispatchers.resetMain()

    private val heard = mutableListOf<String>()

    private fun TestScope.harness(api: FakeJellyfinApi = FakeJellyfinApi()): TestHarness {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { Announcer.events.collect { heard += it } }
        return TestHarness(api, testScheduler, temp.newFolder())
    }

    @Test fun theSleepTimerAndBedtimeAreSaidInTheProfilesWords() = runTest {
        val h = harness()
        val model = h.enter(kid)
        model.setSleepOption(SleepTimer.Option.Minutes(15))
        model.sleepFired()
        h.session.profile.value = grownUp
        model.setSleepOption(SleepTimer.Option.AfterThisEpisode)
        model.setSleepOption(SleepTimer.Option.Off)
        model.sleepFired()
        assertEquals(
            listOf(
                "Okay! We'll stop in 15 minutes",
                "Time for bed! Your show is paused.",
                "Sleep timer set: stops after this episode",
                "Sleep timer off",
                "Sleep timer finished. Playback is paused.",
            ),
            heard,
        )
    }

    @Test fun marksAreSaidOnceTheyAreMade() = runTest {
        val api = FakeJellyfinApi().apply { fullItems["film"] = movie("film") }
        val h = harness(api)
        val model = h.enter(grownUp)
        model.setPlayed(true, movie("film"))
        model.setPlayed(false, movie("film"))
        h.settle()
        assertEquals(listOf("film marked watched", "film marked unwatched"), heard)

        heard.clear()
        h.session.profile.value = kid
        model.setPlayed(true, movie("film"))
        assertTrue("a kid marks nothing, so nothing is said", heard.isEmpty())
    }

    @Test fun takingOutOfContinueWatchingIsSaid() = runTest {
        val h = harness()
        val model = h.enter(grownUp)
        model.removeFromContinueWatching(movie("film"))
        assertEquals(listOf("film removed from Continue Watching"), heard)
    }

    @Test fun surpriseMeSaysWhatItPicked() = runTest {
        val h = harness()
        val model = h.enter(kid)
        model.rows.value = listOf(HomeRow("New", listOf(movie("film"))))
        assertTrue(model.surpriseMe(nowMs = 10_000))
        assertEquals(listOf("Playing film!"), heard)
    }

    @Test fun aCurfewIsSaid() = runTest {
        val h = harness(FakeJellyfinApi().apply { fullItems["film"] = movie("film") })
        val model = h.enter(kid)
        model.elapsedNowMs = { 0L }
        model.localTimeNow = { LocalTime.of(23, 0) }
        model.setKidCurfew(kid.id, CurfewWindow(enabled = true, startMinute = 7 * 60, endMinute = 19 * 60))
        model.play(movie("film"))
        h.settle()
        assertEquals("film", model.curfewBlocked.value?.id)
        assertEquals(listOf("Time to wind down — the shows are asleep right now."), heard)
    }

    @Test fun upNextNamesTheEpisodeAndTheSeconds() {
        val copy = SpokenCopy(kid = true)
        assertEquals("Up next: Episode 4, e4 — starting in 15 seconds", copy.upNext(episode("e4", "s", 4), 15))
        assertEquals("Up next: film — starting in 15 seconds", copy.upNext(movie("film"), 15))
        assertEquals("Speed 1.5×", SpokenCopy.speedChanged(1.5))
    }

    /** TalkBack reads a state each time it changes: three times in a countdown, not fifteen. */
    @Test fun theCountdownsStateStepsByFive() {
        val said = (15 downTo 0).map(::upNextStateDescription)
        assertEquals(3, said.distinct().size)
        assertEquals("Starting within 15 seconds", said.first())
        assertEquals("Starting within 10 seconds", upNextStateDescription(10))
        assertEquals("Starting within 5 seconds", said.last())
    }

    @Test fun nothingIsKeptForWhoeverComesNext() = runTest {
        Announcer.say("said to nobody")
        harness()
        assertTrue(heard.isEmpty())
    }
}
