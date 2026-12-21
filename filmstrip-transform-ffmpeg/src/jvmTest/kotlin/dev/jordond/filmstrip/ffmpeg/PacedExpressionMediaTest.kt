package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ffmpeg.support.EXPRESSION_SAMPLE_RATE
import dev.jordond.filmstrip.ffmpeg.support.evaluatedOverSecond
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.motion.pacedExpression
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class PacedExpressionMediaTest {
  @Test
  fun `a linear curve evaluates to its paced figure`() = assertAgrees(Easing.Linear)

  @Test
  fun `an ease in curve evaluates to its paced figure`() = assertAgrees(Easing.EaseIn)

  @Test
  fun `an ease out curve evaluates to its paced figure`() = assertAgrees(Easing.EaseOut)

  @Test
  fun `an ease in out curve evaluates to its paced figure`() = assertAgrees(Easing.EaseInOut)

  private fun assertAgrees(easing: Easing) {
    val samples = evaluatedOverSecond(easing.pacedExpression("t"))
    FRACTIONS.forEach { fraction ->
      val sample = samples[(fraction * EXPRESSION_SAMPLE_RATE).toInt()].toDouble()
      withClue("$easing at $fraction") { sample shouldBe (easing.paced(fraction) plusOrMinus TOLERANCE) }
    }
  }

  private companion object {
    val FRACTIONS = listOf(0.25, 0.4, 0.5, 0.6, 0.75)
    const val TOLERANCE = 1e-6
  }
}
