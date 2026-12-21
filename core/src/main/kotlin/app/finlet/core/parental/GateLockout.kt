package app.finlet.core.parental

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The shared 3-strike gate lockout — one counter for the math gate AND the
 * parent-PIN gate, so a patient kid can't brute-force either by mashing
 * guesses. After [MAX_ATTEMPTS] wrong answers the gate locks; successive
 * lockouts escalate 60s -> 5min -> 15min until a correct answer resets the
 * ladder. Failures, the lockout deadline, and the escalation level round-trip
 * through [encode]/[decode] so force-quitting the app never resets the clock.
 *
 * Port of the iOS `AppStore` "Settings gate" lockout (MovieTime/App/
 * AppStore.swift, `GateLockState` / `registerGateFailure` /
 * `resetGateFailures` / `gateLockoutRemaining`). The persisted blob stores
 * the deadline as epoch millis (iOS stores a Swift `Date`); the two apps
 * never share this blob, so the shape only has to survive OUR relaunches.
 */
class GateLockout(
    /** Injected clock — epoch millis. */
    private val nowMillis: () -> Long = System::currentTimeMillis,
    initialState: State = State(),
) {

    @Serializable
    data class State(
        val failures: Int = 0,
        val lockoutLevel: Int = 0,
        val lockedUntilEpochMillis: Long? = null,
    )

    var state: State = initialState
        private set

    /** Millis until the gate accepts guesses again (0 when not locked out). */
    val remainingMillis: Long
        get() {
            val until = state.lockedUntilEpochMillis ?: return 0
            return (until - nowMillis()).coerceAtLeast(0)
        }

    val isLockedOut: Boolean get() = remainingMillis > 0

    /**
     * One gate submission (math answer or PIN compare result). Returns false
     * without side effects while locked out — even a CORRECT answer is
     * rejected during the window. Otherwise a correct answer resets failures
     * AND the escalation level; a wrong one registers a strike.
     */
    fun attempt(correct: Boolean): Boolean {
        if (isLockedOut) return false
        if (correct) reset() else registerFailure()
        return correct
    }

    /** A successful gate/PIN entry resets failures AND the escalation level. */
    fun reset() {
        state = State()
    }

    /**
     * One wrong answer. At [MAX_ATTEMPTS] the gate locks for the current
     * escalation level's duration, the level climbs, and the failure counter
     * restarts for the next window.
     */
    fun registerFailure() {
        var next = state.copy(failures = state.failures + 1)
        if (next.failures >= MAX_ATTEMPTS) {
            next = State(
                failures = 0,
                lockoutLevel = next.lockoutLevel + 1,
                lockedUntilEpochMillis =
                    nowMillis() + lockoutDurationSeconds(next.lockoutLevel) * 1000,
            )
        }
        state = next
    }

    /**
     * Persistable blob, or null when the state is pristine (the store removes
     * the blob instead of writing a default — same as iOS).
     */
    fun encode(json: Json = Json): ByteArray? {
        if (state == State()) return null
        return json.encodeToString(State.serializer(), state).encodeToByteArray()
    }

    companion object {
        const val MAX_ATTEMPTS = 3
        val LOCKOUT_DURATIONS_SECONDS = listOf(60L, 300L, 900L)

        /** Pure escalation rule; the ladder caps at its top rung. */
        fun lockoutDurationSeconds(level: Int): Long =
            LOCKOUT_DURATIONS_SECONDS[level.coerceIn(0, LOCKOUT_DURATIONS_SECONDS.size - 1)]

        /** Hydrates a persisted blob; garbage (or null) means a fresh state. */
        fun decode(
            blob: ByteArray?,
            nowMillis: () -> Long = System::currentTimeMillis,
            json: Json = Json { ignoreUnknownKeys = true },
        ): GateLockout {
            val state = blob?.let {
                runCatching { json.decodeFromString(State.serializer(), it.decodeToString()) }.getOrNull()
            } ?: State()
            return GateLockout(nowMillis, state)
        }
    }
}
