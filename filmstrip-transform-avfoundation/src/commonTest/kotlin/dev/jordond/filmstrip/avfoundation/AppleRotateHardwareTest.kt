package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.effects.geometry.frameToSource
import dev.jordond.filmstrip.effects.geometry.rotate
import dev.jordond.filmstrip.effects.geometry.turnedFrame
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestScratch
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.Foundation.NSFileManager
import kotlin.io.encoding.Base64
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
class AppleRotateHardwareTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `a thirty degree turn draws the bounding box with black corners`() =
    runTest(timeout = TIMEOUT) {
      val source = fixture(SOURCE)
      val rotate = Rotate(THIRTY)
      val quarter = exported(composition(source, Rotate(QUARTER_TURN)), "rotate-quarter")
      val sourceSize = Size(quarter.height, quarter.width)
      val frame = rotate.turnedFrame(sourceSize)

      val composition = composition(source, rotate)
      planned(composition) shouldBe frame
      val turned = exported(composition, "rotate-free")
      withClue("the turned export decoded at ${turned.width}x${turned.height}") {
        Size(turned.width, turned.height) shouldBe frame
      }

      val turn = Turn(rotate, sourceSize, frame)
      val flat = turn.flatPoints(quarter).shouldNotBeEmpty()
      assertReadsQuarter(turned, quarter, turn, flat.minBy { turn.fromCentre(it) }, "the point nearest the centre")
      assertReadsQuarter(turned, quarter, turn, flat.maxBy { turn.fromCentre(it) }, "the point nearest the edge")

      corners(frame).forEach { corner ->
        withClue("the corner at $corner maps to ${turn.sourceOf(corner)}, which has to fall outside $sourceSize") {
          turn.inside(corner, margin = 0) shouldBe false
        }
        val read = turned.read(corner)
        withClue("the corner at $corner outside the turned picture read $read") {
          (read.first <= BLACK && read.second <= BLACK && read.third <= BLACK).shouldBeTrue()
        }
      }
    }

  @Test
  fun `a turn over a taller frame leaves fill bars and black corners`() =
    runTest(timeout = TIMEOUT) {
      assertTurnedOverBars(AlphaClips.OPAQUE, "rotate-bars")
    }

  @Test
  fun `a half transparent source turns over a fill with black corners and a blended picture`() =
    runTest(timeout = TIMEOUT) {
      assertTurnedOverBars(AlphaClips.HALF, "rotate-alpha")
    }

  @Test
  fun `a row across a turned edge reads the source and black outside the core image ramp`() =
    runTest(timeout = TIMEOUT) {
      val rotate = Rotate(THIRTY)
      val plain = exportedClip(AlphaClips.OPAQUE, null, false, "rotate-edge-plain", fill = null)
      val turned = exportedClip(AlphaClips.OPAQUE, rotate, false, "rotate-edge", fill = null)
      val turn = Turn(rotate, Size(plain.width, plain.height), Size(turned.width, turned.height))
      val (inside, outside) = turn.edgeProbes(turned.height / 2.0, CORE_IMAGE_TURN_EDGE_RAMP_PX.toDouble())
      val drawn = turned.pixel(inside)
      val expected = plain.read(turn.sourceOf(inside))
      withClue("two pixels inside the edge at $inside read $drawn, the source reads $expected") {
        (distance(drawn, expected) <= DRIFT).shouldBeTrue()
      }
      val black = turned.pixel(outside)
      withClue("two pixels outside the edge at $outside read $black") {
        (black.first <= BLACK && black.second <= BLACK && black.third <= BLACK).shouldBeTrue()
      }
    }

  private suspend fun assertTurnedOverBars(
    clip: String,
    name: String,
  ) {
    val rotate = Rotate(THIRTY)
    val plain = exportedClip(clip, null, false, "$name-plain")
    val turned = exportedClip(clip, rotate, true, name)
    val turn = Turn(rotate, Size(plain.width, plain.height), Size(turned.width, turned.height))

    val bar = turned.read(Point(turned.width / 2.0, 2.0))
    withClue("the top bar read $bar") {
      (distance(bar, Triple(FILL_RED, FILL_GREEN, FILL_BLUE)) <= DRIFT).shouldBeTrue()
    }
    turn.corners(CORNER_INSET).forEach { corner ->
      val read = turned.read(corner)
      withClue("the corner at $corner read $read") {
        (read.first <= BLACK && read.second <= BLACK && read.third <= BLACK).shouldBeTrue()
      }
    }
    val flat =
      (1..STEPS)
        .flatMap { row ->
          (1..STEPS).map { column ->
            Point(turned.width * column / (STEPS + 1.0), turn.top + turn.contentHeight * row / (STEPS + 1.0))
          }
        }.filter { turn.inside(it, margin = FLAT) && plain.isFlatAround(turn.sourceOf(it)) }
    withClue("no point fell inside the turned picture") { flat.shouldNotBeEmpty() }
    flat.forEach { point ->
      val drawn = turned.read(point)
      val expected = plain.read(turn.sourceOf(point))
      withClue("$point maps to ${turn.sourceOf(point)} and read $drawn, the source reads $expected") {
        (distance(drawn, expected) <= DRIFT).shouldBeTrue()
      }
    }
  }

  private suspend fun exportedClip(
    clip: String,
    rotate: Rotate?,
    taller: Boolean,
    name: String,
    fill: Fill? = Fill.Solid(FILL),
  ): FrameProbe {
    val composition =
      compositionOf {
        clip(MediaSource.ofBytes(Base64.decode(clip)))
        if (fill != null) fill(fill)
        if (rotate != null || taller) {
          effects {
            if (rotate != null) rotate(rotate.degrees)
            if (taller) crop(AspectRatio.Portrait, fit = Fit.Contain)
          }
        }
      }
    return exported(composition, name, ExportSpec(videoRate = VideoRate.Fixed(COLOR_READ_BITRATE)))
  }

  private fun composition(
    source: String,
    rotate: Rotate?,
  ): Composition =
    compositionOf {
      clip(MediaSource.ofPath(source)) { trim(0.seconds, 1.seconds) }
      if (rotate != null) effects { rotate(rotate.degrees) }
    }

  private suspend fun planned(composition: Composition): Size =
    when (val verdict = filmstrip.plan(composition, ExportSpec())) {
      is Verdict.Capable -> verdict.plan.output.size
      is Verdict.Degraded -> verdict.plan.output.size
      is Verdict.Incapable -> error(verdict.reasons.joinToString { it.message })
    }

  private suspend fun exported(
    composition: Composition,
    name: String,
    spec: ExportSpec = ExportSpec(),
  ): FrameProbe {
    val output = TestScratch.directory + "filmstrip-apple-$name.mp4"
    withContext(Dispatchers.Default) {
      val statuses = filmstrip.export(composition, spec, MediaSink.ofPath(output)).toList()
      when (val finished = statuses.last()) {
        is ExportStatus.Failure -> error(finished.error.message)
        else -> finished.shouldBeInstanceOf<ExportStatus.Success>()
      }
    }
    return frameOf(output).also { NSFileManager.defaultManager.removeItemAtPath(output, null) }
  }

  private fun assertReadsQuarter(
    turned: FrameProbe,
    quarter: FrameProbe,
    turn: Turn,
    point: Point,
    name: String,
  ) {
    val drawn = turned.read(point)
    val expected = quarter.read(turn.quarterOf(point))
    withClue("$name at $point read $drawn, and the quarter turn reads $expected at ${turn.quarterOf(point)}") {
      (distance(drawn, expected) <= DRIFT).shouldBeTrue()
    }
  }

  private fun corners(frame: Size): List<Point> {
    val near = EDGE.toDouble()
    val farX = (frame.width - EDGE).toDouble()
    val farY = (frame.height - EDGE).toDouble()
    return listOf(Point(near, near), Point(farX, near), Point(near, farY), Point(farX, farY))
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

    fun corners(inset: Int): List<Point> {
      val right = left + contentWidth - inset
      val bottom = top + contentHeight - inset
      return listOf(
        Point(left + inset, top + inset),
        Point(right, top + inset),
        Point(left + inset, bottom),
        Point(right, bottom),
      )
    }

    fun edgeProbes(
      row: Double,
      band: Double,
    ): Pair<Point, Point> {
      var low = 0.0
      var high = output.width / 2.0
      repeat(BISECTIONS) {
        val middle = (low + high) / 2
        if (inside(Point(middle, row), margin = 0)) high = middle else low = middle
      }
      val edge = Point(high, row)
      val at = sourceOf(edge)
      val dx = sourceOf(Point(edge.x + 1, edge.y))
      val dy = sourceOf(Point(edge.x, edge.y + 1))
      val outward =
        sourceOf(Point(edge.x - OUTSIDE_STEP, edge.y)).let {
          when {
            it.x < 0 -> Point(-1.0, 0.0)
            it.x > source.width -> Point(1.0, 0.0)
            it.y < 0 -> Point(0.0, -1.0)
            else -> Point(0.0, 1.0)
          }
        }
      val jx = Point(dx.x - at.x, dx.y - at.y)
      val jy = Point(dy.x - at.x, dy.y - at.y)
      val det = jx.x * jy.y - jy.x * jx.y
      val direction = Point((outward.x * jy.y - jy.x * outward.y) / det, (jx.x * outward.y - outward.x * jx.y) / det)
      val length = hypot(direction.x, direction.y)
      val unit = Point(direction.x / length, direction.y / length)
      return Point(edge.x - unit.x * band, edge.y - unit.y * band) to
        Point(edge.x + unit.x * band, edge.y + unit.y * band)
    }

    fun quarterOf(point: Point): Point {
      val at = sourceOf(point)
      return Point(at.y, source.width - at.x)
    }

    fun fromCentre(point: Point): Double = hypot(point.x - frame.width / 2.0, point.y - frame.height / 2.0)

    fun flatPoints(quarter: FrameProbe): List<Point> =
      (1..STEPS)
        .flatMap { row ->
          (1..STEPS).map { column ->
            Point(frame.width * column / (STEPS + 1.0), frame.height * row / (STEPS + 1.0))
          }
        }.filter { inside(it, margin = FLAT) && quarter.isFlatAround(quarterOf(it)) }
  }

  private companion object {
    const val SOURCE = "apple_export_a.mp4"
    val TIMEOUT = 2.seconds * 60
    const val THIRTY = 30
    const val QUARTER_TURN = 90
    const val EDGE = 4
    const val FLAT = 12
    const val STEPS = 12

    const val DRIFT = 36

    const val FLAT_DRIFT = 12
    const val CORNER_INSET = 6
    const val BISECTIONS = 30
    const val OUTSIDE_STEP = 0.01
    const val CORE_IMAGE_TURN_EDGE_RAMP_PX = 2
    val FILL = ArgbColor(0xFF3060A0)
    const val FILL_RED = 0x30
    const val FILL_GREEN = 0x60
    const val FILL_BLUE = 0xA0

    const val BLACK = 24

    fun FrameProbe.pixel(at: Point): Triple<Int, Int, Int> = at((at.x / width).toFloat(), (at.y / height).toFloat())

    fun FrameProbe.read(at: Point): Triple<Int, Int, Int> = average((at.x / width).toFloat(), (at.y / height).toFloat())

    fun FrameProbe.isFlatAround(at: Point): Boolean {
      val middle = read(at)
      return (-1..1).flatMap { dx -> (-1..1).map { dy -> Point(at.x + dx * FLAT, at.y + dy * FLAT) } }.all {
        distance(read(it), middle) <= FLAT_DRIFT
      }
    }
  }
}
