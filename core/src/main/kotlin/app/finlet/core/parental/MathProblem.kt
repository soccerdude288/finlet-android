package app.finlet.core.parental

import kotlin.random.Random

/**
 * "Ask a grown-up" — a single, instant arithmetic problem (add, subtract, or
 * a small times-table). Trivial for an adult; the 3-strike lockout is what
 * actually keeps a persistent kid out, not the difficulty.
 *
 * Port of iOS `AppStore.mathChallenge()` (MovieTime/App/AppStore.swift).
 * Question strings use the same typographic minus (U+2212) and times
 * (U+00D7) signs as iOS.
 */
data class MathProblem(val question: String, val answer: Int)

class MathProblemGenerator(private val random: Random = Random.Default) {

    fun next(): MathProblem = when (random.nextInt(3)) {
        0 -> {
            val a = random.nextInt(2, 10)
            val b = random.nextInt(2, 10)
            MathProblem("$a + $b", a + b)
        }
        1 -> {
            // Bigger first so the answer is never negative.
            val a = random.nextInt(5, 10)
            val b = random.nextInt(1, a + 1)
            MathProblem("$a − $b", a - b)
        }
        else -> {
            val a = random.nextInt(2, 6)
            val b = random.nextInt(2, 6)
            MathProblem("$a × $b", a * b)
        }
    }
}
