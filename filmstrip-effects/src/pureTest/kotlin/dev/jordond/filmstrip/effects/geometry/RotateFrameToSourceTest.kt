package dev.jordond.filmstrip.effects.geometry

import dev.jordond.filmstrip.geometry.Size
import io.kotest.assertions.withClue
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.test.Test

class RotateFrameToSourceTest {
  private val size = Size(200, 100)

  @Test
  fun theFrameCentreReadsTheInputCentre() {
    for (degrees in listOf(10, 30, 45, 135, 350)) {
      val (u, v) = map(Rotate(degrees).frameToSource(size), 0.5f, 0.5f)

      withClue("$degrees degrees") {
        u shouldBe (0.5f plusOrMinus 1e-5f)
        v shouldBe (0.5f plusOrMinus 1e-5f)
      }
    }
  }

  @Test
  fun anglesReduceModuloAFullTurn() {
    Rotate(-30).frameToSource(size).toList() shouldBe Rotate(330).frameToSource(size).toList()
    Rotate(390).frameToSource(size).toList() shouldBe Rotate(30).frameToSource(size).toList()
    Rotate(360).frameToSource(size).toList() shouldBe floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f).toList()
  }

  @Test
  fun quarterTurnsAreExactConstants() {
    Rotate(90).frameToSource(size).toList() shouldBe floatArrayOf(0f, -1f, 0f, 1f, 0f, 0f, 0f, 1f, 1f).toList()
    Rotate(180).frameToSource(size).toList() shouldBe floatArrayOf(-1f, 0f, 0f, 0f, -1f, 0f, 1f, 1f, 1f).toList()
    Rotate(270).frameToSource(size).toList() shouldBe floatArrayOf(0f, 1f, 0f, -1f, 0f, 0f, 1f, 0f, 1f).toList()
    Rotate(-90).frameToSource(size).toList() shouldBe Rotate(270).frameToSource(size).toList()
  }

  @Test
  fun theInputCornersLandOnTheEdgesOfTheTurnedFrame() {
    for (degrees in listOf(30, 135)) {
      val rotate = Rotate(degrees)
      val turned = rotate.turnedFrame(size)
      val inverse = invert(rotate.frameToSource(size))
      val corners = listOf(0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f)
      val points = corners.map { (u, v) -> map(inverse, u, v) }
      val halfWidth = points.maxOf { abs(it.first - 0.5f) } * turned.width
      val halfHeight = points.maxOf { abs(it.second - 0.5f) } * turned.height

      withClue("$degrees degrees") {
        halfWidth shouldBe (turned.width / 2f plusOrMinus 1.5f)
        halfHeight shouldBe (turned.height / 2f plusOrMinus 1.5f)
      }
    }
  }

  @Test
  fun aCornerPixelReadsOutsideOnlyWhenTurned() {
    val turned = Rotate(30).turnedFrame(size)
    val corner = map(Rotate(30).frameToSource(size), 0.5f / turned.width, 0.5f / turned.height)
    val plain = map(Rotate(0).frameToSource(size), 0.5f / size.width, 0.5f / size.height)

    (corner.first < 0f || corner.first > 1f || corner.second < 0f || corner.second > 1f) shouldBe true
    (plain.first in 0f..1f && plain.second in 0f..1f) shouldBe true
  }

  @Test
  fun aPixelRoundTripsThroughTheMatrixAndItsInverse() {
    for (degrees in listOf(10, 30, 45, 135, 350)) {
      val rotate = Rotate(degrees)
      val turned = rotate.turnedFrame(size)
      val matrix = rotate.frameToSource(size)
      val inverse = invert(matrix)
      val u = 0.3f
      val v = 0.7f
      val (su, sv) = map(matrix, u, v)
      val (bu, bv) = map(inverse, su, sv)

      withClue("$degrees degrees") {
        (bu * turned.width) shouldBe (u * turned.width plusOrMinus 1e-4f)
        (bv * turned.height) shouldBe (v * turned.height plusOrMinus 1e-4f)
      }
    }
  }

  private fun map(
    matrix: FloatArray,
    u: Float,
    v: Float,
  ): Pair<Float, Float> = Pair(matrix[0] * u + matrix[3] * v + matrix[6], matrix[1] * u + matrix[4] * v + matrix[7])

  private fun invert(m: FloatArray): FloatArray {
    val det = m[0] * m[4] - m[3] * m[1]
    val a = m[4] / det
    val b = -m[3] / det
    val c = -m[1] / det
    val d = m[0] / det
    return floatArrayOf(a, c, 0f, b, d, 0f, -(a * m[6] + b * m[7]), -(c * m[6] + d * m[7]), 1f)
  }
}
