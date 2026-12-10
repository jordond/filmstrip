package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.color.ycbcrCodes
import dev.jordond.filmstrip.color.ycbcrReading
import dev.jordond.filmstrip.edit.CompositionBuilder
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.HDR_CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.HLG_CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.test.FrameCodes
import dev.jordond.filmstrip.test.assumeDecodesTenBitHevc
import dev.jordond.filmstrip.test.assumeEncodesHdr
import dev.jordond.filmstrip.test.eightBitFrameCodesAt
import dev.jordond.filmstrip.test.tenBitFrameCodesAt
import dev.jordond.filmstrip.transform.internal.slideOffsetPx
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.transform.internal.wipeEdgePx
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalFilmstripApi::class)
class AndroidHdrWipeExportMediaTest {
  private val probe = Media3ExportProbe(Media3RoutePicker.Device)

  @Test
  fun aWipeOnKeptPqPicksPixelsAtTheSharedEdge() =
    runTest(timeout = TIMEOUT) { assertPicks(HDR_CLIP, HdrTransfer.Pq, Shape.Wipe) }

  @Test
  fun aWipeOnKeptHlgPicksPixelsAtTheSharedEdge() =
    runTest(timeout = TIMEOUT) { assertPicks(HLG_CLIP, HdrTransfer.Hlg, Shape.Wipe) }

  @Test
  fun aSlideOnKeptPqPicksPixelsAtTheSharedOffset() =
    runTest(timeout = TIMEOUT) { assertPicks(HDR_CLIP, HdrTransfer.Pq, Shape.Slide) }

  @Test
  fun aSlideOnKeptHlgPicksPixelsAtTheSharedOffset() =
    runTest(timeout = TIMEOUT) { assertPicks(HLG_CLIP, HdrTransfer.Hlg, Shape.Slide) }

  @Test
  fun aPushOnKeptPqPicksPixelsAtTheSharedOffset() =
    runTest(timeout = TIMEOUT) { assertPicks(HDR_CLIP, HdrTransfer.Pq, Shape.Push) }

  @Test
  fun aPushOnKeptHlgPicksPixelsAtTheSharedOffset() =
    runTest(timeout = TIMEOUT) { assertPicks(HLG_CLIP, HdrTransfer.Hlg, Shape.Push) }

  @Test
  fun aWipeToneMappedToSdrPicksPixelsAtTheSharedEdge() =
    runTest(timeout = TIMEOUT) { assertToneMappedPicks(Shape.Wipe) }

  @Test
  fun aPushToneMappedToSdrPicksPixelsAtTheSharedOffset() =
    runTest(timeout = TIMEOUT) { assertToneMappedPicks(Shape.Push) }

  private suspend fun assertPicks(
    clip: String,
    transfer: HdrTransfer,
    shape: Shape,
  ) {
    probe.filmstrip.assumeEncodesHdr()
    val colour = tenBitCodesFromSignal(transfer.signalFromNits(authoredHdrNits(COLOUR)))[0]
    assertPicksAgainst(clip, shape, KEPT_SPEC, colour, "kept $transfer") { file, slot ->
      tenBitFrameCodesAt(file, outputSlotTime(slot, RATE))
    }
  }

  private suspend fun assertToneMappedPicks(shape: Shape) {
    assumeDecodesTenBitHevc()
    val colour =
      BT709.ycbcrCodes(COLOUR.red * WIDEN, COLOUR.green * WIDEN, COLOUR.blue * WIDEN, EIGHT_BITS, fullRange = false)[0]
    assertPicksAgainst(HDR_CLIP, shape, TONE_MAPPED_SPEC, colour, "PQ tone mapped") { file, slot ->
      eightBitFrameCodesAt(file, outputSlotTime(slot, RATE))
    }
  }

  private suspend fun assertPicksAgainst(
    clip: String,
    shape: Shape,
    spec: ExportSpec,
    colour: Int,
    grade: String,
    frameAt: (File, Long) -> FrameCodes,
  ) {
    val source = probe.fixture(clip)
    val kind = shape.kind(TransitionEdge.Start)
    val moved = probe.export(compositionOf { clipsFor(source, kind) }, spec)
    val plain = probe.export(compositionOf { plainFor(source) }, spec)
    var separated = 0

    listOf(true, false).forEach { clipIsLater ->
      val window = if (clipIsLater) IN_WINDOW else OUT_WINDOW
      listOf(window.first + window.count() / 2 - 1, window.first + window.count() / 2).forEach { slot ->
        val picture = frameAt(plain, slot)
        val width = picture.size.width
        val progress = transitionProgressAt(slot, window, Easing.Linear)
        val edge = if (shape == Shape.Wipe) wipeEdgePx(progress, width) else slideOffsetPx(progress, width)
        val read = frameAt(moved, slot)
        ROWS.forEach { fraction ->
          val row = (picture.size.height * fraction).toInt()
          listOf(edge - 1, edge).forEach { x ->
            val expected = expectedLuma(shape, picture, colour, edge, clipIsLater, x, row)
            val pictureAt = expectedLuma(shape, picture, colour, edge, !clipIsLater, x, row)
            if (abs(expected - pictureAt) > 2 * PIXEL_NOISE) separated++
            val got = read.lumaAt(x, row)
            withClue("$grade $shape slot $slot column $x of edge $edge row $row read $got against $expected") {
              abs(got - expected) shouldBeLessThanOrEqual PIXEL_NOISE
            }
          }
        }
      }
    }
    withClue("$grade $shape: the picture must differ from the colour at some probe by twice the noise") {
      separated shouldBeGreaterThan 0
    }
  }

  private fun expectedLuma(
    shape: Shape,
    picture: FrameCodes,
    colour: Int,
    edge: Int,
    clipIsLater: Boolean,
    x: Int,
    row: Int,
  ): Int {
    val width = picture.size.width
    val later = x < edge
    if (later != clipIsLater) return colour
    val source =
      when {
        later && shape != Shape.Wipe -> x + width - edge
        !later && shape == Shape.Push -> x - edge
        else -> x
      }
    return picture.lumaAt(source, row)
  }

  private fun CompositionBuilder.clipsFor(
    source: MediaSource,
    kind: TransitionKind,
  ) {
    clip(source) {
      transitionIn(kind, EDGE)
      transitionOut(kind, EDGE)
    }
    fill(Fill.Solid(COLOUR))
  }

  private fun CompositionBuilder.plainFor(source: MediaSource) {
    clip(source)
    fill(Fill.Solid(COLOUR))
  }

  private enum class Shape {
    Wipe,
    Slide,
    Push,
    ;

    fun kind(from: TransitionEdge): TransitionKind =
      when (this) {
        Wipe -> TransitionKind.Wipe(from)
        Slide -> TransitionKind.Slide(from)
        Push -> TransitionKind.Push(from)
      }
  }

  private companion object {
    val RATE = FrameRate.of(30)
    val KEPT_SPEC =
      ExportSpec(
        heightPx = 360,
        videoRate = VideoRate.Fixed(Bitrate.mbps(DETAIL_MBPS)),
        hdr = HdrMode.KeepHdr,
      ).withFrameRate(RATE)
    val TONE_MAPPED_SPEC =
      ExportSpec(heightPx = 360, videoRate = VideoRate.Fixed(Bitrate.mbps(DETAIL_MBPS)), hdr = HdrMode.ToneMapToSdr)
        .withFrameRate(RATE)
        .withKeyFrameInterval(outputSlotTime(1, RATE))
    val BT709 = ycbcrReading(BT709_MATRIX, BT709_MATRIX, BT709_MATRIX)
    const val BT709_MATRIX = 1
    const val EIGHT_BITS = 8
    const val WIDEN = 257
    const val DETAIL_MBPS = 20
    val EDGE = 400.milliseconds
    val COLOUR = ArgbColor(0xFF2060C0.toInt())
    val IN_WINDOW = 0L..11L
    val OUT_WINDOW = 48L..59L
    const val PIXEL_NOISE = 6
    val ROWS = listOf(0.25, 0.5)
  }
}
