package app.finlet.core.parental

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ports the gate-lockout assertions from iOS AppStoreTests
 * (testGateLocksOutAfterRepeatedWrongGuesses, testPINSharesGateLockout,
 * testGateLockoutEscalationLadder, testGateLockoutPersistsAcrossStoreRebuild).
 */
class GateLockoutTest {

    private var now = 1_000_000L
    private val lockout = GateLockout(nowMillis = { now })

    @Test
    fun locksOutAfterRepeatedWrongGuesses() {
        repeat(GateLockout.MAX_ATTEMPTS) {
            assertFalse(lockout.attempt(correct = false))
        }
        assertTrue("gate should be locked out", lockout.remainingMillis > 0)
        // Even the RIGHT answer is rejected during the lockout window.
        assertFalse(lockout.attempt(correct = true))
    }

    @Test
    fun correctAnswerBeforeThirdStrikeResetsCounter() {
        lockout.attempt(correct = false)
        lockout.attempt(correct = false)
        assertTrue(lockout.attempt(correct = true))
        assertEquals(GateLockout.State(), lockout.state)
        // Two more wrong answers don't lock — the counter restarted.
        lockout.attempt(correct = false)
        lockout.attempt(correct = false)
        assertFalse(lockout.isLockedOut)
    }

    @Test
    fun escalationLadder() {
        assertEquals(60L, GateLockout.lockoutDurationSeconds(0))
        assertEquals(300L, GateLockout.lockoutDurationSeconds(1))
        assertEquals(900L, GateLockout.lockoutDurationSeconds(2))
        // The ladder caps at its top rung.
        assertEquals(900L, GateLockout.lockoutDurationSeconds(9))
    }

    @Test
    fun successiveLockoutsEscalate() {
        repeat(GateLockout.MAX_ATTEMPTS) { lockout.registerFailure() }
        assertEquals(60_000L, lockout.remainingMillis)
        assertEquals(1, lockout.state.lockoutLevel)

        // Wait out the first window, then strike out again.
        now += 60_000
        assertEquals(0, lockout.remainingMillis)
        repeat(GateLockout.MAX_ATTEMPTS) { assertFalse(lockout.attempt(correct = false)) }
        assertEquals(300_000L, lockout.remainingMillis)
        assertEquals(2, lockout.state.lockoutLevel)

        // Third window: 15 minutes.
        now += 300_000
        repeat(GateLockout.MAX_ATTEMPTS) { lockout.registerFailure() }
        assertEquals(900_000L, lockout.remainingMillis)

        // A correct answer after the window resets the WHOLE ladder.
        now += 900_000
        assertTrue(lockout.attempt(correct = true))
        assertEquals(GateLockout.State(), lockout.state)
        repeat(GateLockout.MAX_ATTEMPTS) { lockout.registerFailure() }
        assertEquals("ladder restarts at 60s after a success", 60_000L, lockout.remainingMillis)
    }

    @Test
    fun remainingCountsDownWithTheClock() {
        repeat(GateLockout.MAX_ATTEMPTS) { lockout.registerFailure() }
        assertEquals(60_000L, lockout.remainingMillis)
        now += 59_999
        assertEquals(1L, lockout.remainingMillis)
        now += 1
        assertEquals(0L, lockout.remainingMillis)
        assertFalse(lockout.isLockedOut)
    }

    @Test
    fun statePersistsAcrossRebuild() {
        // Force-quitting the app must not reset the lockout clock: a rebuilt
        // instance hydrates the persisted state from the blob.
        repeat(GateLockout.MAX_ATTEMPTS) { lockout.registerFailure() }
        val blob = lockout.encode()
        assertNotNull(blob)

        val rebuilt = GateLockout.decode(blob, nowMillis = { now })
        assertTrue("lockout survives a relaunch", rebuilt.remainingMillis > 0)
        assertEquals(lockout.state, rebuilt.state)
    }

    @Test
    fun pristineStateEncodesToNullAndGarbageDecodesFresh() {
        // The store removes the blob instead of writing a default (iOS
        // parity), and a corrupt blob hydrates as a fresh state.
        assertNull(lockout.encode())
        lockout.registerFailure()
        assertNotNull("partial failures persist too", lockout.encode())
        lockout.reset()
        assertNull(lockout.encode())

        val fresh = GateLockout.decode("garbage".encodeToByteArray(), nowMillis = { now })
        assertEquals(GateLockout.State(), fresh.state)
        assertEquals(GateLockout.State(), GateLockout.decode(null, nowMillis = { now }).state)
    }
}
