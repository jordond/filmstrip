package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.geometry.CropRect
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.effects.geometry.frameToSource
import dev.jordond.filmstrip.effects.geometry.turnedFrame
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.placedOn
import dev.jordond.filmstrip.effects.overlay.rectOn
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.AuthoredColors
import dev.jordond.filmstrip.test.OverlayPixels
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.geometry.containScale
import dev.jordond.filmstrip.transform.internal.geometry.frameAfter
import dev.jordond.filmstrip.webcodecs.internal.BrowserProber
import dev.jordond.filmstrip.webcodecs.internal.preview.toBrowserPreview
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test

class BrowserTurnExportMediaTest {
  @Test
  fun anyAngleTurnsTheQuadrantsAboutTheCentreAndLeavesBlackCorners() =
    runTest {
      for (degrees in ANGLES) {
        val turn = Rotate(degrees)
        val frame = exported(single(quadrantClip(), listOf(turn))).last()
        val model = TurnModel(turn, SOURCE, Size(frame.width, frame.height), Size(frame.width, frame.height), 0, 0)

        withClue("Rotate($degrees)") {
          Size(frame.width, frame.height) shouldBe frameAfter(turn, SOURCE)
          model.assertDrawn(frame)
        }
      }
    }

  @Test
  fun aRowAcrossATurnedEdgeReadsTheSourceInsideAndBlackOutside() =
    runTest {
      val turn = Rotate(THIRTY)
      val frame = exported(single(quadrantClip(), listOf(turn))).last()
      val model = TurnModel(turn, SOURCE, Size(frame.width, frame.height), Size(frame.width, frame.height), 0, 0)

      model.assertEdgeBand(frame)
    }

  @Test
  fun aCropBelowACompositionTurnLeavesNoCutAwayColourInACorner() =
    runTest {
      for (degrees in CROP_ANGLES) {
        val crop = CropRect(CENTRE)
        val turn = Rotate(degrees)
        val composition =
          Composition(
            tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(quadrantClip()), effects = listOf(crop))))),
            effects = listOf(turn),
            audio = AudioSpec.Remove,
          )
        val frame = exported(composition).last()
        val cropped = frameAfter(crop, SOURCE)
        val output = Size(frame.width, frame.height)
        val turned = turn.turnedFrame(cropped)
        val scale = containScale(turned, output)
        val content = Size((turned.width * scale).roundToInt(), (turned.height * scale).roundToInt())

        withClue("Rotate($degrees) planned $output for a turned frame of $turned") {
          output.height shouldBe turned.height
          content shouldBe turned
        }
        TurnModel(turn, cropped, output, content, (output.width - content.width) / 2, 0)
          .assertDrawn(frame, tolerance = SCALED_TOLERANCE, seam = CROP_SEAM)
      }
    }

  @Test
  fun aTurnOnALetterboxedClipKeepsRedBarsAndBlackCorners() =
    runTest {
      val turn = Rotate(THIRTY)
      val composition = letterboxed(turn)
      val frame = exported(composition).last()
      val output = Size(frame.width, frame.height)
      val turned = turn.turnedFrame(SOURCE)
      val scale = containScale(turned, output)
      val content = Size((turned.width * scale).roundToInt(), (turned.height * scale).roundToInt())
      val model = TurnModel(turn, SOURCE, output, content, (output.width - content.width) / 2, 0)

      assertReads(Rgb.Red, frame.at(0.03, 0.5), "the left bar", Rgb.DEFAULT_TOLERANCE.toFloat())
      assertReads(Rgb.Red, frame.at(0.97, 0.5), "the right bar", Rgb.DEFAULT_TOLERANCE.toFloat())
      model.assertDrawn(frame, tolerance = SCALED_TOLERANCE)
    }

  @Test
  fun aClipOverlayUnderATurnTurnsWithThePicture() =
    runTest {
      val clip = makeClip(width = BADGED.width, height = BADGED.height, frames = FRAMES, color = Rgb.Blue)
      val badge = ImageOverlay(BADGE_IMAGE, Corner.TopStart)
      val turn = Rotate(THIRTY)
      val composition =
        Composition(
          tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(clip), effects = listOf(badge))))),
          effects = listOf(turn),
          audio = AudioSpec.Remove,
        )
      val written = exported(composition)
      val frame = written.last()
      val rect = badge.placedOn(BADGED, BADGE_PNG).rectOn(BADGED)
      val matrix = turn.frameToSource(BADGED)
      val at = turnedPointOf(matrix, rect.middleX, 1.0 - rect.middleY)

      assertReads(BADGE, frame.at(at.first, 1.0 - at.second), "the turned badge", Rgb.DEFAULT_TOLERANCE.toFloat())

      val preview = previewOf(composition)
      try {
        val previewed =
          preview
            .frameAt(
              outputSlotTime(written.lastIndex.toLong(), FrameRate.of(RATE)),
            ).shouldNotBeNull()
        assertReads(
          frame.at(at.first, 1.0 - at.second),
          previewed.at(at.first, 1.0 - at.second),
          "the preview's turned badge",
          Rgb.DEFAULT_TOLERANCE.toFloat(),
        )
      } finally {
        preview.release()
      }
    }

  @Test
  fun aPreviewDrawsTheTurnedFrameTheExportWrites() =
    runTest {
      val composition = single(quadrantClip(), listOf(Rotate(THIRTY)))
      val written = exported(composition)
      val slot = written.lastIndex
      val preview = previewOf(composition)
      try {
        val drawn = preview.frameAt(outputSlotTime(slot.toLong(), FrameRate.of(RATE))).shouldNotBeNull()
        val matrix = Rotate(THIRTY).frameToSource(SOURCE)
        val quadrants = listOf(0.25 to 0.25, 0.75 to 0.25, 0.25 to 0.75, 0.75 to 0.75)
        val inside = quadrants.map { (x, y) -> turnedPointOf(matrix, x, 1.0 - y).let { it.first to 1.0 - it.second } }
        for ((x, y) in inside + listOf(0.02 to 0.02, 0.98 to 0.98, 0.98 to 0.02)) {
          assertReads(
            written[slot].at(x, y),
            drawn.at(x, y),
            "the preview at ($x, $y)",
            Rgb.DEFAULT_TOLERANCE.toFloat(),
          )
        }
      } finally {
        preview.release()
      }
    }

  private suspend fun letterboxed(turn: Rotate): Composition {
    val opener = makeClip(width = OPENER.width, height = OPENER.height, frames = FRAMES)
    return Composition(
      tracks =
        listOf(
          Track(
            listOf(
              Clip(MediaSource.ofBytes(opener)),
              Clip(MediaSource.ofBytes(quadrantClip()), effects = listOf(turn)),
            ),
          ),
        ),
      audio = AudioSpec.Remove,
      fill = Fill.Solid(FILL),
    )
  }

  private suspend fun exported(composition: Composition): List<OutputFrame> =
    decodeFrames(outputOf(exportOf(composition, MediaSink.Uri(""))))

  private suspend fun previewOf(composition: Composition) =
    webCodecsExportEngine(
      components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build(),
      prober = BrowserProber(),
    ).resolve(composition, ExportSpec(videoCodec = VideoCodec.H264, audioCodec = AudioCodec.None))
      .shouldBeInstanceOf<ResolveResult.Resolved>()
      .composition
      .toBrowserPreview(composition)

  private fun single(
    bytes: ByteArray,
    clipEffects: List<EffectSpec>,
  ): Composition =
    Composition(
      tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(bytes), effects = clipEffects)))),
      audio = AudioSpec.Remove,
    )

  private suspend fun quadrantClip(): ByteArray =
    makePixelClip(width = SOURCE.width, height = SOURCE.height, frameRate = FrameRate.of(RATE)) { _, x, y ->
      quadrantOf((x + 0.5) / SOURCE.width, (y + 0.5) / SOURCE.height)
    }

  private companion object {
    val SOURCE = Size(128, 64)
    val OPENER = Size(160, 96)
    val BADGED = Size(256, 128)
    val BADGE_PNG = Size(8, 4)
    val BADGE_IMAGE: ImageSource =
      ImageSource.ofBytes(OverlayPixels.pngOf(BADGE_PNG, AuthoredColors.MID_GREEN.argb))
    val BADGE = rgbOf(AuthoredColors.MID_GREEN.argb)
    val CENTRE = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
    val ANGLES = listOf(10, 30, 45, 135, 350)
    val CROP_ANGLES = listOf(20, 30, 55)
    val FILL = ArgbColor(0xFFDC1E1E)
    const val THIRTY = 30
    const val SCALED_TOLERANCE = 40f
    const val CROP_SEAM = 6.0
    const val RATE = 30
    const val FRAMES = 4
  }
}

internal fun turnedPointOf(
  matrix: FloatArray,
  sourceU: Double,
  sourceV: Double,
): Pair<Double, Double> {
  val a = matrix[0].toDouble()
  val b = matrix[3].toDouble()
  val c = matrix[1].toDouble()
  val d = matrix[4].toDouble()
  val determinant = a * d - b * c
  val x = sourceU - matrix[6]
  val y = sourceV - matrix[7]
  return (d * x - b * y) / determinant to (-c * x + a * y) / determinant
}

internal fun quadrantOf(
  x: Double,
  y: Double,
): Rgb =
  when {
    y < 0.5 && x < 0.5 -> Rgb.Red
    y < 0.5 -> Rgb.Blue
    x < 0.5 -> Rgb.Green
    else -> Rgb.Grey
  }

private class TurnModel(
  private val turn: Rotate,
  private val input: Size,
  private val frame: Size,
  private val content: Size,
  private val left: Int,
  private val top: Int,
) {
  private val matrix = turn.frameToSource(input)
  private val scale = content.width.toDouble() / turn.turnedFrame(input).width

  fun sourceOf(
    x: Int,
    y: Int,
  ): Pair<Double, Double> {
    val u = (x + 0.5 - left) / content.width
    val v = 1.0 - (y + 0.5 - top) / content.height
    val sourceU = matrix[0] * u + matrix[3] * v + matrix[6]
    val sourceV = matrix[1] * u + matrix[4] * v + matrix[7]
    return sourceU to 1.0 - sourceV
  }

  private fun depthOf(source: Pair<Double, Double>): Double =
    minOf(
      source.first * input.width,
      (1.0 - source.first) * input.width,
      source.second * input.height,
      (1.0 - source.second) * input.height,
    ) * scale

  private fun seamOf(source: Pair<Double, Double>): Double =
    minOf(abs(source.first - 0.5) * input.width, abs(source.second - 0.5) * input.height) * scale

  fun assertDrawn(
    drawn: OutputFrame,
    flat: Rgb? = null,
    tolerance: Float = Rgb.DEFAULT_TOLERANCE.toFloat(),
    seam: Double = SEAM,
  ) {
    var interior = 0
    var corners = 0
    for (row in 0 until content.height step STEP) {
      for (column in 0 until content.width step STEP) {
        val x = left + column
        val y = top + row
        val source = sourceOf(x, y)
        val depth = depthOf(source)
        val read = drawn.at((x + 0.5) / frame.width, (y + 0.5) / frame.height)
        if (depth <= -DEPTH && !onContentEdge(column, row)) {
          withClue("($x, $y) maps outside the source at $source") {
            assertReads(Rgb.Black, read, "($x, $y)", tolerance)
          }
          corners++
        } else if (depth >= DEPTH && seamOf(source) >= seam && !onContentEdge(column, row)) {
          val expected = flat ?: quadrantOf(source.first, source.second)
          assertReads(expected, read, "($x, $y) from $source", tolerance)
          interior++
        }
      }
    }
    withClue("the grid found no interior point") { (interior > 0) shouldBe true }
    withClue("the grid found no corner point") { (corners > 0) shouldBe true }
    val right = content.width - 1 - CORNER
    val bottom = content.height - 1 - CORNER
    var checked = 0
    for ((column, row) in listOf(CORNER to CORNER, right to CORNER, CORNER to bottom, right to bottom)) {
      if (depthOf(sourceOf(left + column, top + row)) > -DEPTH) continue
      val x = left + column
      val y = top + row
      assertReads(
        Rgb.Black,
        drawn.at((x + 0.5) / frame.width, (y + 0.5) / frame.height),
        "the corner at ($x, $y)",
        tolerance,
      )
      checked++
    }
    withClue("no bounding box corner fell outside the turned picture") { (checked > 0) shouldBe true }
  }

  private fun onContentEdge(
    column: Int,
    row: Int,
  ): Boolean =
    column < EDGE_SKIP || row < EDGE_SKIP || column >= content.width - EDGE_SKIP || row >= content.height - EDGE_SKIP

  fun assertEdgeBand(drawn: OutputFrame) {
    var swept = 0
    for (row in (content.height / 2) until content.height) {
      val y = top + row
      val edge = (0 until content.width).firstOrNull { depthOf(sourceOf(left + it, y)) >= 0.0 } ?: continue
      if (edge <= BAND + 1) continue
      val inside = sourceOf(left + edge + BAND, y)
      if (depthOf(inside) < BAND || seamOf(inside) < SEAM) continue
      val x = left + edge
      assertReads(
        quadrantOf(inside.first, inside.second),
        drawn.at((x + BAND + 0.5) / frame.width, (y + 0.5) / frame.height),
        "$BAND px inside the edge at $edge on row $y",
        Rgb.DEFAULT_TOLERANCE.toFloat(),
      )
      assertReads(
        Rgb.Black,
        drawn.at((x - BAND - 0.5) / frame.width, (y + 0.5) / frame.height),
        "$BAND px outside the edge at $edge on row $y",
        Rgb.DEFAULT_TOLERANCE.toFloat(),
      )
      swept++
    }
    withClue("only $swept rows crossed the turned edge with a flat source beside them") {
      (swept >= SWEPT_ROWS) shouldBe true
    }
  }

  private companion object {
    const val STEP = 3
    const val SEAM = 8.0
    const val BAND = 3
    const val SWEPT_ROWS = 8
    const val DEPTH = 8.0
    const val EDGE_SKIP = 3
    const val CORNER = 2
  }
}
