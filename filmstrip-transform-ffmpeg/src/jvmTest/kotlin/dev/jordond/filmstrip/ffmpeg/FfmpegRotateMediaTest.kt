package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.effects.geometry.Scale
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.effects.geometry.frameToSource
import dev.jordond.filmstrip.effects.geometry.rotate
import dev.jordond.filmstrip.effects.geometry.turnedFrame
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.RED
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.CHANNEL_DRIFT
import dev.jordond.filmstrip.ffmpeg.support.pixelAt
import dev.jordond.filmstrip.ffmpeg.support.proRes4444Clip
import dev.jordond.filmstrip.ffmpeg.support.proRes4444TwoTone
import dev.jordond.filmstrip.ffmpeg.support.regionAverage
import dev.jordond.filmstrip.ffmpeg.support.sourceSize
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.geometry.blendOverFill
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.doubles.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration

class FfmpegRotateMediaTest {
  private val fixture = FfmpegExportFixture()

  @Test
  fun `a thirty degree turn draws the picture turned onto the planned frame`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      assertTurned(THIRTY)
    }

  @Test
  fun `a forty five degree turn draws the picture turned onto the planned frame`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      assertTurned(FORTY_FIVE)
    }

  @Test
  fun `a thirty degree turn followed by a scale writes the planned size`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val (plan, output) = exported(listOf(Rotate(THIRTY), Scale(SCALED_HEIGHT)), "rotate-scale")

      plan.output.size.height shouldBe SCALED_HEIGHT
      fixture.sourceSize(output) shouldBe plan.output.size
      output.delete()
    }

  @Test
  fun `a turn over a taller frame leaves red bars, black corners and the source inside`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val source = proRes4444TwoTone(WIDE, SHORT, LEFT, RIGHT, alpha = OPAQUE)
      val rotate = Rotate(THIRTY)
      val (plan, output) =
        exported(listOf(rotate), "rotate-bars", clip = source, fill = Fill.Solid(RED), portrait = true)
      val size = plan.output.size
      val turn = Turn(rotate, Size(WIDE, SHORT), size)
      val path = output.absolutePath

      assertRed(pixelAt(path, size.width / 2, 2), "the top bar")
      assertRed(pixelAt(path, size.width / 2, size.height - 2), "the bottom bar")
      corners(turn).forEach { corner ->
        val read = pixelAt(path, corner.x.toInt(), corner.y.toInt())
        withClue("the corner at $corner read $read") {
          (read.first <= CHANNEL_DRIFT && read.second <= CHANNEL_DRIFT && read.third <= CHANNEL_DRIFT).shouldBeTrue()
        }
      }
      var checked = 0
      for (row in 1..GRID) {
        for (column in 1..GRID) {
          val point = Point(size.width * column / (GRID + 1.0), turn.top + turn.contentHeight * row / (GRID + 1.0))
          val at = turn.sourceOf(point)
          val seam = abs(at.x - WIDE / 2.0)
          if (!turn.inside(point, margin = SEAM) || seam < SEAM) continue
          val expected = if (at.x < WIDE / 2.0) LEFT else RIGHT
          val read = pixelAt(path, point.x.roundToInt(), point.y.roundToInt())
          withClue("$point maps to $at and read $read, expected $expected") {
            near(Triple(read.first.toDouble(), read.second.toDouble(), read.third.toDouble()), expected.asDoubles())
              .shouldBeTrue()
          }
          checked++
        }
      }
      withClue("no grid point fell inside the turned picture") { (checked > 0).shouldBeTrue() }
      output.delete()
    }

  @Test
  fun `a half transparent source turns over red with black corners and a blended picture`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val source = proRes4444Clip(WIDE, SHORT, SOURCE_RED, SOURCE_GREEN, SOURCE_BLUE, alpha = HALF_ALPHA)
      val rotate = Rotate(THIRTY)
      val (plan, output) =
        exported(listOf(rotate), "rotate-alpha", clip = source, fill = Fill.Solid(RED), portrait = true)
      val size = plan.output.size
      val turn = Turn(rotate, Size(WIDE, SHORT), size)
      val path = output.absolutePath

      corners(turn).forEach { corner ->
        val read = pixelAt(path, corner.x.toInt(), corner.y.toInt())
        withClue("the corner at $corner read $read") {
          (read.first <= CHANNEL_DRIFT && read.second <= CHANNEL_DRIFT && read.third <= CHANNEL_DRIFT).shouldBeTrue()
        }
      }
      val centre = pixelAt(path, size.width / 2, size.height / 2)
      val expected =
        Triple(
          blendOverFill(SOURCE_RED, HALF_ALPHA, 255),
          blendOverFill(SOURCE_GREEN, HALF_ALPHA, 0),
          blendOverFill(SOURCE_BLUE, HALF_ALPHA, 0),
        )
      withClue("the centre read $centre, expected $expected") {
        (abs(centre.first - expected.first) <= CHANNEL_DRIFT).shouldBeTrue()
        (abs(centre.second - expected.second) <= CHANNEL_DRIFT).shouldBeTrue()
        (abs(centre.third - expected.third) <= CHANNEL_DRIFT).shouldBeTrue()
      }
      output.delete()
    }

  @Test
  fun `a row across a turned edge reads the source from inside the band and black from outside it`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val source = proRes4444Clip(WIDE, SHORT, SOURCE_RED, SOURCE_GREEN, SOURCE_BLUE, alpha = OPAQUE)
      val rotate = Rotate(THIRTY)
      val (plan, output) = exported(listOf(rotate), "rotate-edge", clip = source)
      val size = plan.output.size
      val turn = Turn(rotate, Size(WIDE, SHORT), size)
      val row = size.height / 2
      val path = output.absolutePath
      val edge = (0 until size.width).first { turn.inside(Point(it + 0.5, row + 0.5), margin = 0) }

      val inside = pixelAt(path, edge + EDGE_BAND, row)
      val outside = pixelAt(path, edge - 1 - EDGE_BAND, row)
      withClue("one pixel inside the edge at $edge read $inside") {
        abs(luma(inside) - luma(SOURCE_RED, SOURCE_GREEN, SOURCE_BLUE)) shouldBeLessThanOrEqual CHANNEL_DRIFT.toDouble()
      }
      withClue("one pixel outside the edge at $edge read $outside") {
        luma(outside) shouldBeLessThanOrEqual CHANNEL_DRIFT.toDouble()
      }
      output.delete()
    }

  private fun luma(pixel: Triple<Int, Int, Int>): Double = luma(pixel.first, pixel.second, pixel.third)

  private fun luma(
    red: Int,
    green: Int,
    blue: Int,
  ): Double = LUMA_RED * red + LUMA_GREEN * green + LUMA_BLUE * blue

  private fun corners(turn: Turn): List<Point> {
    val near = CORNER_INSET.toDouble()
    val right = turn.left + turn.contentWidth - CORNER_INSET
    val bottom = turn.top + turn.contentHeight - CORNER_INSET
    val left = turn.left + near
    val top = turn.top + near
    return listOf(Point(left, top), Point(right, top), Point(left, bottom), Point(right, bottom))
  }

  private fun assertRed(
    pixel: Triple<Int, Int, Int>,
    name: String,
  ) {
    withClue("$name read $pixel") { (pixel.first > 200 && pixel.second < 60 && pixel.third < 60).shouldBeTrue() }
  }

  private fun Triple<Int, Int, Int>.asDoubles() = Triple(first.toDouble(), second.toDouble(), third.toDouble())

  private suspend fun assertTurned(degrees: Int) {
    val source = fixture.landscape
    val sourceSize = fixture.sourceSize(source)
    val rotate = Rotate(degrees)
    val (plan, output) = exported(listOf(rotate), "rotate-$degrees")
    val frame = rotate.turnedFrame(sourceSize)

    plan.output.size shouldBe frame
    fixture.sourceSize(output) shouldBe frame

    val turn = Turn(rotate, sourceSize, frame)
    val centre = Point(frame.width / 2.0, frame.height / 2.0)
    assertReadsSource(output, source, turn, centre, "the centre")

    val inner = innerPoint(source, turn).shouldNotBeNull()
    assertReadsSource(output, source, turn, inner, "a point toward the corner")

    val corner = Point(PROBE.toDouble(), PROBE.toDouble())
    withClue("the corner maps to ${turn.sourceOf(corner)}, which has to fall outside $sourceSize") {
      turn.inside(corner, margin = 0) shouldBe false
    }
    val read = regionAverage(output.absolutePath, corner.x.toInt(), corner.y.toInt(), PROBE, Duration.ZERO)
    withClue("the corner outside the turned picture read $read") {
      read.toList().all { it <= CHANNEL_DRIFT }.shouldBeTrue()
    }
    output.delete()
  }

  private fun innerPoint(
    source: File,
    turn: Turn,
  ): Point? {
    val candidates =
      (STEPS downTo 1).flatMap { row ->
        (STEPS downTo 1).map { column ->
          Point(
            turn.output.width / 2.0 * (1 + column / (STEPS + 1.0)),
            turn.output.height / 2.0 * (1 + row / (STEPS + 1.0)),
          )
        }
      }
    return candidates.firstOrNull { point -> turn.inside(point, margin = FLAT) && isFlat(source, turn.sourceOf(point)) }
  }

  private fun isFlat(
    source: File,
    at: Point,
  ): Boolean {
    val middle = read(source, at)
    return listOf(
      Point(at.x - FLAT, at.y),
      Point(at.x + FLAT, at.y),
      Point(at.x, at.y - FLAT),
      Point(at.x, at.y + FLAT),
    ).all { near(read(source, it), middle) }
  }

  private fun assertReadsSource(
    output: File,
    source: File,
    turn: Turn,
    point: Point,
    name: String,
  ) {
    val drawn = read(output, point)
    val expected = read(source, turn.sourceOf(point))
    withClue("$name at $point read $drawn, and the source reads $expected at ${turn.sourceOf(point)}") {
      near(drawn, expected).shouldBeTrue()
    }
  }

  private fun read(
    file: File,
    at: Point,
  ): Triple<Double, Double, Double> =
    regionAverage(file.absolutePath, at.x.roundToInt() - PROBE / 2, at.y.roundToInt() - PROBE / 2, PROBE, Duration.ZERO)

  private fun near(
    a: Triple<Double, Double, Double>,
    b: Triple<Double, Double, Double>,
  ): Boolean = a.toList().zip(b.toList()).all { (x, y) -> abs(x - y) <= CHANNEL_DRIFT }

  private suspend fun exported(
    effects: List<EffectSpec>,
    name: String,
    clip: File = fixture.landscape,
    fill: Fill? = null,
    portrait: Boolean = false,
  ): Pair<ExportPlan, File> {
    val output = File.createTempFile("filmstrip-$name", ".mp4").also { it.delete() }
    val composition =
      compositionOf {
        clip(MediaSource.ofPath(clip.absolutePath))
        effects {
          effects.forEach { add(it) }
          if (portrait) crop(AspectRatio.Portrait, fit = Fit.Contain)
        }
        if (fill != null) fill(fill)
      }
    val plan =
      when (val verdict = fixture.filmstrip.plan(composition, ExportSpec())) {
        is Verdict.Capable -> verdict.plan
        is Verdict.Degraded -> verdict.plan
        is Verdict.Incapable -> error(verdict.reasons.joinToString { it.message })
      }
    val finished =
      fixture.filmstrip
        .export(plan, MediaSink.ofPath(output.absolutePath))
        .toList()
        .last()
    if (finished is ExportStatus.Failure) error(finished.error.message)
    finished.shouldBeInstanceOf<ExportStatus.Success>()
    return plan to output
  }

  private data class Point(
    val x: Double,
    val y: Double,
  )

  private class Turn(
    rotate: Rotate,
    val source: Size,
    val output: Size,
  ) {
    private val matrix = rotate.frameToSource(source)
    val frame = rotate.turnedFrame(source)
    private val scale = minOf(output.width / frame.width.toDouble(), output.height / frame.height.toDouble())
    val contentWidth = frame.width * scale
    val contentHeight = frame.height * scale
    val left = (output.width - contentWidth) / 2
    val top = (output.height - contentHeight) / 2

    fun sourceOf(point: Point): Point {
      val u = (point.x - left) / contentWidth
      val v = 1 - (point.y - top) / contentHeight
      val su = matrix[0] * u + matrix[3] * v + matrix[6]
      val sv = matrix[1] * u + matrix[4] * v + matrix[7]
      return Point(su * source.width, (1 - sv) * source.height)
    }

    fun inside(
      point: Point,
      margin: Int,
    ): Boolean {
      val at = sourceOf(point)
      return at.x in margin.toDouble()..(source.width - margin).toDouble() &&
        at.y in margin.toDouble()..(source.height - margin).toDouble()
    }
  }

  private companion object {
    const val THIRTY = 30
    const val FORTY_FIVE = 45
    const val SCALED_HEIGHT = 1080
    const val PROBE = 8
    const val FLAT = 12
    const val STEPS = 8
    const val WIDE = 320
    const val SHORT = 160
    const val GRID = 4
    const val SEAM = 8
    const val OPAQUE = 255
    const val HALF_ALPHA = 128
    const val SOURCE_RED = 200
    const val SOURCE_GREEN = 40
    const val SOURCE_BLUE = 40
    const val CORNER_INSET = 2
    const val EDGE_BAND = 1
    const val LUMA_RED = 0.299
    const val LUMA_GREEN = 0.587
    const val LUMA_BLUE = 0.114
    val LEFT = Triple(220, 40, 40)
    val RIGHT = Triple(40, 40, 220)
  }
}
