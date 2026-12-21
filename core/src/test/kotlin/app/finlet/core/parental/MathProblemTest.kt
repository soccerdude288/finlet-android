package app.finlet.core.parental

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Port of iOS testMathChallengeAnswerMatchesQuestion (MovieTimeTests/
 * AppStoreTests.swift), plus operand-range checks per operator.
 */
class MathProblemTest {

    @Test
    fun answerMatchesQuestionAndIsNeverNegative() {
        val generator = MathProblemGenerator(Random(42))
        var sawAdd = false
        var sawSubtract = false
        var sawMultiply = false

        repeat(300) {
            val (question, answer) = generator.next()
            val op = when {
                " + " in question -> "+"
                " − " in question -> "−"
                " × " in question -> "×"
                else -> { fail("unexpected question format: $question"); return }
            }
            val parts = question.split(" $op ")
            assertEquals("unexpected question format: $question", 2, parts.size)
            val a = parts[0].toInt()
            val b = parts[1].toInt()
            val expected = when (op) {
                "+" -> { sawAdd = true; assertTrue(a in 2..9); assertTrue(b in 2..9); a + b }
                "−" -> { sawSubtract = true; assertTrue(a in 5..9); assertTrue(b in 1..a); a - b }
                else -> { sawMultiply = true; assertTrue(a in 2..5); assertTrue(b in 2..5); a * b }
            }
            assertEquals("wrong answer for $question", expected, answer)
            assertTrue("answer should never be negative: $question", answer >= 0)
        }

        assertTrue("all three problem kinds appear", sawAdd && sawSubtract && sawMultiply)
    }

    @Test
    fun seededGeneratorIsDeterministic() {
        val a = MathProblemGenerator(Random(7))
        val b = MathProblemGenerator(Random(7))
        repeat(20) {
            assertEquals(a.next(), b.next())
        }
    }
}
