package app.finlet.android

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SignInAttemptTest {
    @Test fun aSecondSubmitWhileOneRunsIsDropped() = runTest {
        val attempt = SignInAttempt()
        val answer = CompletableDeferred<Unit>()
        var sent = 0
        repeat(2) { attempt.start(this) { sent++; answer.await() } }
        // However long the server takes.
        testScheduler.advanceTimeBy(60_000)
        attempt.start(this) { sent++ }
        advanceUntilIdle()
        assertEquals(1, sent)
        assertTrue(attempt.working.value)
        answer.complete(Unit)
        advanceUntilIdle()
        assertFalse(attempt.working.value)
        attempt.start(this) { sent++ }
        advanceUntilIdle()
        assertEquals(2, sent)
    }

    @Test fun backCallsItOffAndTheNextOneIsItsOwn() = runTest {
        val attempt = SignInAttempt()
        var entered = false
        attempt.start(this) { kotlinx.coroutines.delay(1_000); entered = true }
        testScheduler.advanceTimeBy(10)
        attempt.cancel()
        val second = CompletableDeferred<Unit>()
        attempt.start(this) { second.await() }
        advanceUntilIdle()
        assertFalse("a cancelled sign-in must not enter later", entered)
        assertTrue("the first one's end is not the second one's", attempt.working.value)
        second.complete(Unit)
        advanceUntilIdle()
        assertFalse(attempt.working.value)
    }

    @Test fun anEnteredSessionEndsItWithoutStoppingItsLoad() = runTest {
        val attempt = SignInAttempt()
        var loaded = false
        attempt.start(this) { attempt.end(); kotlinx.coroutines.delay(1_000); loaded = true }
        testScheduler.advanceTimeBy(10)
        assertFalse(attempt.working.value)
        attempt.cancel()
        advanceUntilIdle()
        assertTrue(loaded)
    }
}
