package dev.jordond.filmstrip.media3

import android.graphics.Bitmap
import android.graphics.Color
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.effects.geometry.frameToSource
import dev.jordond.filmstrip.effects.geometry.turnedFrame
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.HDR_CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.test.assumeEncodesHdr
import dev.jordond.filmstrip.test.writeAtomically
import dev.jordond.filmstrip.transform.internal.geometry.blendOverFill
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import dev.jordond.filmstrip.edit.Clip as EditClip

class AndroidRotateMediaTest {
  private val probe = Media3ExportProbe()

  @Test
  fun aThirtyDegreeTurnDrawsTheBoundingBoxWithBlackCorners() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture()
      val rotate = Rotate(THIRTY)
      val sourceSize =
        probe
          .infoOf(source)
          .video
          .shouldNotBeNull()
          .displaySize
      val frame = rotate.turnedFrame(sourceSize)

      val plan = probe.plan(composition(source, rotate), ExportSpec())
      plan.output.size shouldBe frame

      val plain = probe.frame(probe.export(composition(source, null), ExportSpec()))
      val turned = probe.frame(probe.export(plan))
      withClue("the turned export decoded at ${turned.width}x${turned.height}") {
        Size(turned.width, turned.height) shouldBe frame
      }

      val turn = Turn(rotate, sourceSize, frame)
      assertReadsPlain(turned, plain, turn, Point(frame.width / 2.0, frame.height / 2.0), "the centre")
      val inner = turn.flatPoints(plain).shouldNotBeNull()
      inner.forEach { assertReadsPlain(turned, plain, turn, it, "a point toward the edge") }

      corners(frame).forEach { corner ->
        withClue("the corner at $corner maps to ${turn.sourceOf(corner)}, which has to fall outside $sourceSize") {
          turn.inside(corner, margin = 0) shouldBe false
        }
        val read = turned.patch(corner)
        withClue("the corner at $corner outside the turned picture read $read") {
          (read.first <= BLACK && read.second <= BLACK && read.third <= BLACK) shouldBe true
        }
      }
    }

  @Test
  fun aTurnOverATallerFrameLeavesFillBarsAndBlackCorners() =
    runTest(timeout = TIMEOUT) {
      assertTurnedOverBars(OPAQUE_ALPHA)
    }

  @Test
  fun aHalfTransparentSourceTurnsOverAFillWithBlackCornersAndABlendedPicture() =
    runTest(timeout = TIMEOUT) {
      assertTurnedOverBars(HALF_ALPHA)
    }

  @Test
  fun aTurnedEdgeReadsTheSourceAndBlackOutsideTheBand() =
    runTest(timeout = TIMEOUT) {
      val rotate = Rotate(THIRTY)
      val picture = picture(OPAQUE_ALPHA)
      val written = probe.written(Composition(listOf(Track(listOf(EditClip(picture)))), listOf(rotate)))
      val turn = Turn(rotate, PICTURE, written.codes.size)
      val (inside, outside) = turn.edgeProbes(written.codes.size.height / 2.0, EDGE_BAND)

      val drawn = written.pixelAt(inside)
      val expected = turn.sourceOf(inside).let { if (it.x < PICTURE.width / 2) WARM_RGB else COOL_RGB }
      withClue("inside the edge at $inside read $drawn, expected $expected") {
        (distance(drawn, expected) <= DRIFT) shouldBe true
      }
      val black = written.pixelAt(outside)
      withClue("outside the edge at $outside read $black") {
        (black.first <= BLACK && black.second <= BLACK && black.third <= BLACK) shouldBe true
      }
    }

  @Test
  fun aTurnOnAKeptGradeWritesHdrWithBlackCorners() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(HDR_CLIP)
      probe.filmstrip.assumeEncodesHdr()
      val rotate = Rotate(THIRTY)
      val plan = probe.plan(Composition(listOf(Track(listOf(EditClip(source)))), listOf(rotate)))
      val file = probe.export(plan)
      val written = probe.infoOf(MediaSource.ofPath(file.path)).video.shouldNotBeNull()
      withClue("a turn on a kept grade wrote an SDR file") { (written.hdrTransfer != null) shouldBe true }
      val frame = probe.frame(file)
      withClue("the frame was ${frame.width} by ${frame.height} and the plan asked for ${plan.output.size}") {
        Size(frame.width, frame.height) shouldBe plan.output.size
      }

      val corner = frame.patch(Point(CORNER_INSET.toDouble() + SIDE, CORNER_INSET.toDouble() + SIDE))
      withClue("the corner read $corner") {
        (corner.first <= BLACK && corner.second <= BLACK && corner.third <= BLACK) shouldBe true
      }
      val centre = frame.patch(Point(frame.width / 2.0, frame.height / 2.0))
      withClue("the centre read $centre") { (centre.first + centre.second + centre.third > 3 * BLACK) shouldBe true }
    }

  private suspend fun assertTurnedOverBars(alpha: Int) {
    val rotate = Rotate(THIRTY)
    val composition =
      Composition(
        listOf(Track(listOf(EditClip(picture(alpha))))),
        listOf(rotate, Crop(AspectRatio.Portrait, fit = Fit.Contain)),
        fill = Fill.Solid(FILL),
      )
    val written = probe.written(composition)
    val frame = written.codes.size
    val turn = Turn(rotate, PICTURE, frame)

    val bar = written.pixelAt(Point(frame.width / 2.0, 2.0))
    withClue("the top bar read $bar") { (distance(bar, FILL_RGB) <= DRIFT) shouldBe true }
    turn.corners(CORNER_INSET).forEach { corner ->
      val read = written.pixelAt(corner)
      withClue("the corner at $corner read $read") {
        (read.first <= BLACK && read.second <= BLACK && read.third <= BLACK) shouldBe true
      }
    }
    var checked = 0
    for (row in 1..STEPS) {
      for (column in 1..STEPS) {
        val point = Point(frame.width * column / (STEPS + 1.0), turn.top + turn.contentHeight * row / (STEPS + 1.0))
        val at = turn.sourceOf(point)
        if (!turn.inside(point, margin = FLAT) || abs(at.x - PICTURE.width / 2.0) < FLAT) continue
        val colour = if (at.x < PICTURE.width / 2) WARM_RGB else COOL_RGB
        val expected =
          Triple(
            blendOverFill(colour.first, alpha, FILL_RGB.first),
            blendOverFill(colour.second, alpha, FILL_RGB.second),
            blendOverFill(colour.third, alpha, FILL_RGB.third),
          )
        val read = written.pixelAt(point)
        withClue("$point maps to $at and read $read, expected $expected") {
          (distance(read, expected) <= DRIFT) shouldBe true
        }
        checked++
      }
    }
    withClue("no point fell inside the turned picture") { (checked > 0) shouldBe true }
  }

  private fun picture(alpha: Int): MediaSource {
    val file = File(probe.context.cacheDir, "rotate-picture-$alpha.png")
    if (!file.exists()) {
      val pixels =
        IntArray(PICTURE.width * PICTURE.height) {
          val rgb = if (it % PICTURE.width < PICTURE.width / 2) WARM else COOL
          (alpha shl ALPHA_SHIFT) or rgb
        }
      val bitmap = Bitmap.createBitmap(pixels, PICTURE.width, PICTURE.height, Bitmap.Config.ARGB_8888)
      file.writeAtomically { bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
    }
    return MediaSource.Image(ImageSource.ofPath(file.path), LENGTH)
  }

  private fun composition(
    source: MediaSource,
    rotate: Rotate?,
  ): Composition = Composition(listOf(Track(listOf(EditClip(source)))), listOfNotNull(rotate))

  private fun assertReadsPlain(
    turned: Bitmap,
    plain: Bitmap,
    turn: Turn,
    point: Point,
    name: String,
  ) {
    val drawn = turned.patch(point)
    val expected = plain.patch(turn.sourceOf(point))
    withClue("$name at $point read $drawn, and the unturned export reads $expected at ${turn.sourceOf(point)}") {
      (distance(drawn, expected) <= DRIFT) shouldBe true
    }
  }

  private fun corners(frame: Size): List<Point> {
    val near = EDGE.toDouble()
    val farX = (frame.width - EDGE - SIDE).toDouble()
    val farY = (frame.height - EDGE - SIDE).toDouble()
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

    fun flatPoints(plain: Bitmap): List<Point>? =
      (STEPS downTo 1)
        .flatMap { row ->
          (STEPS downTo 1).map { column ->
            Point(frame.width / 2.0 * (1 + column / (STEPS + 1.0)), frame.height / 2.0 * (1 + row / (STEPS + 1.0)))
          }
        }.filter { inside(it, margin = FLAT) && plain.isFlatAround(sourceOf(it)) }
        .take(2)
        .takeIf { it.isNotEmpty() }
  }

  private companion object {
    const val THIRTY = 30
    const val SIDE = 8
    const val EDGE = 4
    val PICTURE = Size(320, 160)
    val LENGTH = 500.milliseconds
    const val OPAQUE_ALPHA = 255
    const val HALF_ALPHA = 128
    const val ALPHA_SHIFT = 24
    const val PNG_QUALITY = 100
    const val WARM = 0xE61E1E
    const val COOL = 0x1E1EE6
    val WARM_RGB = Triple(0xE6, 0x1E, 0x1E)
    val COOL_RGB = Triple(0x1E, 0x1E, 0xE6)
    val FILL = ArgbColor(0xFF2F4F6F)
    val FILL_RGB = Triple(0x2F, 0x4F, 0x6F)
    const val CORNER_INSET = 6
    const val BISECTIONS = 30
    const val OUTSIDE_STEP = 0.01
    const val EDGE_BAND = 2.0

    fun Written.pixelAt(at: Point): Triple<Int, Int, Int> =
      pixelAt(at.x.roundToInt().coerceIn(0, codes.size.width - 1), at.y.roundToInt().coerceIn(0, codes.size.height - 1))

    const val FLAT = 12
    const val STEPS = 8

    const val DRIFT = 36

    const val BLACK = 24

    fun Bitmap.patch(at: Point): Triple<Int, Int, Int> {
      val left = (at.x.roundToInt() - SIDE / 2).coerceIn(0, width - SIDE)
      val top = (at.y.roundToInt() - SIDE / 2).coerceIn(0, height - SIDE)
      var red = 0
      var green = 0
      var blue = 0
      for (x in left until left + SIDE) {
        for (y in top until top + SIDE) {
          val pixel = getPixel(x, y)
          red += Color.red(pixel)
          green += Color.green(pixel)
          blue += Color.blue(pixel)
        }
      }
      val sampled = SIDE * SIDE
      return Triple(red / sampled, green / sampled, blue / sampled)
    }

    fun Bitmap.isFlatAround(at: Point): Boolean {
      val middle = patch(at)
      return listOf(
        Point(at.x - FLAT, at.y),
        Point(at.x + FLAT, at.y),
        Point(at.x, at.y - FLAT),
        Point(at.x, at.y + FLAT),
      ).all { distance(patch(it), middle) <= DRIFT }
    }
  }
}
