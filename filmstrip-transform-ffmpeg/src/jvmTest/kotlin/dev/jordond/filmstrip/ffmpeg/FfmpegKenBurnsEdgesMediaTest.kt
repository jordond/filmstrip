package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.effects.geometry.kenBurnsEdges
import dev.jordond.filmstrip.effects.geometry.regionAt
import dev.jordond.filmstrip.ffmpeg.support.EXPRESSION_SAMPLE_RATE
import dev.jordond.filmstrip.ffmpeg.support.evaluatedOverSecond
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.motion.Easing
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class FfmpegKenBurnsEdgesMediaTest {
  @Test
  fun `every easing writes the edges regionAt gives across the span`() {
    Easing.entries.forEach { easing ->
      val pan = KenBurns(FROM, TO, easing)
      val edges = edgesOver(pan, offset = SPAN_OFFSET)
      FRACTIONS.forEach { fraction ->
        val region = pan.regionAt(SPAN_START + LENGTH * fraction, SPAN)
        val sample = (fraction * EXPRESSION_SAMPLE_RATE).toInt()
        withClue("$easing at $fraction") {
          assertEdges(edges.map { it[sample] }, region)
        }
      }
    }
  }

  @Test
  fun `before the span the edges hold the start and after it they hold the end`() {
    Easing.entries.forEach { easing ->
      val pan = KenBurns(FROM, TO, easing)
      val before = edgesOver(pan, offset = 0.0)
      val after = edgesOver(pan, offset = 3.0)
      withClue("$easing before") { assertEdges(before.map { it[MIDDLE] }, FROM) }
      withClue("$easing after") { assertEdges(after.map { it[MIDDLE] }, TO) }
    }
  }

  private fun edgesOver(
    pan: KenBurns,
    offset: Double,
  ): List<FloatArray> = kenBurnsEdges(pan, SPAN, clock = "(t+$offset)").map { evaluatedOverSecond(it) }

  private fun assertEdges(
    read: List<Float>,
    expected: NormalizedRect,
  ) {
    read.zip(expected.edges()).forEach { (sample, edge) -> sample.toDouble() shouldBe (edge plusOrMinus TOLERANCE) }
  }

  private fun NormalizedRect.edges(): List<Double> =
    listOf(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble())

  private companion object {
    val FROM = NormalizedRect(0.1f, 0.15f, 0.9f, 0.85f)
    val TO = NormalizedRect(0.35f, 0.3f, 0.65f, 0.55f)
    val SPAN_START = 1500.milliseconds
    const val SPAN_OFFSET = 1.5
    val LENGTH = 1.seconds
    val SPAN = TimeRange.of(SPAN_START, SPAN_START + LENGTH)
    val FRACTIONS = listOf(0.25, 0.4, 0.5, 0.6, 0.75)
    const val TOLERANCE = 1e-6
    const val MIDDLE = EXPRESSION_SAMPLE_RATE / 2
  }
}
