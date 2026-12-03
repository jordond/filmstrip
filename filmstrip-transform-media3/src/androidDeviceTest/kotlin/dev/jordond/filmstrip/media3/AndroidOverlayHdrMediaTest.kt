package dev.jordond.filmstrip.media3

import android.graphics.Color
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.TextOverlay
import dev.jordond.filmstrip.effects.overlay.placedOn
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.Anchor
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.HDR_CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.HLG_CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.style.TextStyle
import dev.jordond.filmstrip.test.HdrOverlayCells
import dev.jordond.filmstrip.test.OverlayPixels.pngOf
import dev.jordond.filmstrip.test.assumeEncodesHdr
import dev.jordond.filmstrip.test.firstTenBitFrame
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import org.junit.AssumptionViolatedException
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.test.Test

class AndroidOverlayHdrMediaTest {
  private val probe = Media3ExportProbe()

  @Test
  fun aWatermarkLandsOnAKeptPqGrade() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(HDR_CLIP)
      probe.filmstrip.assumeEncodesHdr()

      val plain = probe.frame(export(source, emptyList()))
      val marked = probe.frame(export(source, listOf(probe.watermark(Corner.BottomEnd))))

      withClue("no watermark on a kept PQ grade") {
        (marked.gainedOver(plain, BOTTOM_END, HdrTransfer.Pq) > COVERED) shouldBe
          true
      }
      withClue("the watermark bled into the far corner") {
        (marked.gainedOver(plain, TOP_START, HdrTransfer.Pq) < UNTOUCHED) shouldBe true
      }
    }

  @Test
  fun aWatermarkLandsOnAKeptHlgGrade() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(HLG_CLIP)
      probe.filmstrip.assumeEncodesHdr()

      val plain = probe.frame(export(source, emptyList()))
      val marked = probe.frame(export(source, listOf(probe.watermark(Corner.BottomEnd))))

      withClue("no watermark on a kept HLG grade") {
        (marked.gainedOver(plain, BOTTOM_END, HdrTransfer.Hlg) > COVERED) shouldBe
          true
      }
      withClue("the watermark bled into the far corner") {
        (marked.gainedOver(plain, TOP_START, HdrTransfer.Hlg) < UNTOUCHED) shouldBe true
      }
    }

  @Test
  fun textIsBurnedInOnAKeptGrade() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(HDR_CLIP)
      probe.filmstrip.assumeEncodesHdr()

      val plain = probe.frame(export(source, emptyList()))
      val captioned = probe.frame(export(source, listOf(caption(Anchor.TopStart))))

      withClue("no burned-in text on a kept grade") {
        (captioned.gainedOver(plain, TOP_START, HdrTransfer.Pq) > COVERED) shouldBe
          true
      }
      withClue("the caption reached the opposite corner") {
        (captioned.gainedOver(plain, BOTTOM_END, HdrTransfer.Pq) < UNTOUCHED) shouldBe true
      }
    }

  @Test
  fun aWatermarkAndTextShareOnePassOnAKeptGrade() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(HDR_CLIP)
      probe.filmstrip.assumeEncodesHdr()

      val plain = probe.frame(export(source, emptyList()))
      val both = probe.frame(export(source, listOf(probe.watermark(Corner.BottomEnd), caption(Anchor.TopStart))))

      withClue("the watermark did not survive sharing a pass") {
        (both.gainedOver(plain, BOTTOM_END, HdrTransfer.Pq) > COVERED) shouldBe true
      }
      withClue("the text did not survive sharing a pass") {
        (both.gainedOver(plain, TOP_START, HdrTransfer.Pq) > COVERED) shouldBe true
      }
    }

  @Test
  fun anOverlayDoesNotCostTheGrade() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(HDR_CLIP)
      probe.filmstrip.assumeEncodesHdr()

      val written = export(source, listOf(probe.watermark(Corner.BottomEnd)))
      val probed = probe.infoOf(MediaSource.ofPath(written.path))
      val video = withClue("the written file has no video track") { probed.video.shouldNotBeNull() }

      withClue("an overlay on a kept grade wrote an SDR file") { (video.hdrTransfer != null) shouldBe true }
    }

  @Test
  fun anOverlayOnAKeptPqGradeIsNotReportedAsApproximated() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(HDR_CLIP)
      probe.filmstrip.assumeEncodesHdr()

      val verdict = probe.filmstrip.plan(marked(source), SPEC)

      val adjustments = (verdict as? Verdict.Degraded)?.adjustments.orEmpty()
      withClue("an overlay on PQ was reported as approximated: $adjustments") {
        adjustments.none { it.kind == AdjustmentKind.EffectApproximated } shouldBe true
      }
    }

  @Test
  fun anOverlayOnAnSdrExportFromAnHdrCapableDeviceIsNotReportedAsApproximated() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture()
      probe.filmstrip.assumeEncodesHdr()

      val verdict = probe.filmstrip.plan(marked(source), ExportSpec(heightPx = 360))

      val adjustments = (verdict as? Verdict.Degraded)?.adjustments.orEmpty()
      withClue("an overlay on an SDR export was reported as approximated: $adjustments") {
        adjustments.none { it.kind == AdjustmentKind.EffectApproximated } shouldBe true
      }
    }

  @Test
  fun anOverlayOnAKeptHlgGradeIsReportedAsBlendingInSceneLight() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(HLG_CLIP)
      probe.filmstrip.assumeEncodesHdr()

      val degraded = probe.filmstrip.plan(marked(source), SPEC).shouldBeInstanceOf<Verdict.Degraded>()

      withClue("an overlay on HLG was planned without reporting its blend: ${degraded.adjustments}") {
        degraded.adjustments.any { it.kind == AdjustmentKind.EffectApproximated } shouldBe true
      }
    }

  @Test
  fun theBlendBoundCanTellAWrongBlend() {
    withClue("a bound of $PATCH_NOISE codes passes a wrong blend, ${HdrOverlayCells.MAX_BLEND_TOLERANCE} is the most") {
      (PATCH_NOISE <= HdrOverlayCells.MAX_BLEND_TOLERANCE) shouldBe true
    }
  }

  private fun marked(source: MediaSource) =
    Composition(listOf(Track(listOf(Clip(source)))), listOf(probe.watermark(Corner.BottomEnd)))

  private fun caption(anchor: Anchor) =
    TextOverlay(
      text = "HELLO",
      style = TextStyle(fontSize = 0.18f, color = ArgbColor(Color.WHITE), backgroundColor = BADGE_COLOR),
      anchor = anchor,
    )

  private suspend fun export(
    source: MediaSource,
    effects: List<EffectSpec>,
  ): File = probe.export(Composition(listOf(Track(listOf(Clip(source)))), effects), SPEC)
}

@RunWith(Parameterized::class)
class AndroidOverlayHdrLevelTest(
  private val grade: Grade,
) {
  private val probe = Media3ExportProbe()

  data class Grade(
    val clip: String,
    val transfer: HdrTransfer,
    val fill: Int,
  ) {
    override fun toString(): String = "$transfer over ${fill.hex()}"
  }

  @Test
  fun everyOverlayCellLandsOnItsPqOrHlgLevel() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(grade.clip)
      probe.filmstrip.assumeEncodesHdr()

      val cells = HdrOverlayCells.CELLS.filter { it.background.argb == grade.fill }
      val plain = firstTenBitFrame(probe.export(letterboxed(source, emptyList()), HDR_LEVEL_SPEC))
      val (fx, fy) = barMark(cells.first()).centreOn(plain.size)
      val inBar =
        miss(
          tenBitCodesFromSignal(grade.transfer.signalFromNits(authoredHdrNits(ArgbColor(grade.fill)))),
          plain.codesAt(fx, fy),
          "the overlay's patch is not in the bar over ${grade.fill.hex()}",
        )
      val misses = if (inBar != null) listOf(inBar) else cells.mapNotNull { missOf(source, it, fx, fy) }

      withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
    }

  private suspend fun missOf(
    source: MediaSource,
    cell: HdrOverlayCells.Cell,
    fx: Float,
    fy: Float,
  ): String? {
    val what = "${cell.overlay} at ${cell.opacity} over ${cell.background} on ${grade.transfer}"
    val reading =
      try {
        firstTenBitFrame(probe.export(letterboxed(source, listOf(barMark(cell))), HDR_LEVEL_SPEC)).codesAt(fx, fy)
      } catch (e: AssumptionViolatedException) {
        throw e
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        return threw(what, e)
      } catch (e: AssertionError) {
        return threw(what, e)
      }
    val (expected, label) = expectedOf(cell, what)
    return miss(expected, reading, label)?.plus(wrongBlendsOf(cell))
  }

  private fun wrongBlendsOf(cell: HdrOverlayCells.Cell): String =
    if (cell.isBlend) {
      ", a signal blend lands at ${cell.signalBlendCodes(grade.transfer).toList()} and an sRGB blend at " +
        "${cell.srgbBlendCodes(grade.transfer).toList()}"
    } else {
      ""
    }

  private fun threw(
    what: String,
    e: Throwable,
  ): String = "$what: threw $e at ${e.stackTrace.firstOrNull()}"

  private fun expectedOf(
    cell: HdrOverlayCells.Cell,
    what: String,
  ): Pair<IntArray, String> =
    if (grade.transfer == HdrTransfer.Hlg && cell.isBlend) {
      tenBitCodesFromSignal(cell.hlgSceneLightSignal()) to "$what in scene light"
    } else {
      cell.codes(grade.transfer) to what
    }

  private fun miss(
    expected: IntArray,
    actual: IntArray,
    what: String,
  ): String? {
    val off = expected.indices.maxOf { abs(expected[it] - actual[it]) }
    return "$what: wrote ${actual.toList()}, expected ${expected.toList()}, $off codes off".takeIf { off > PATCH_NOISE }
  }

  private fun barMark(cell: HdrOverlayCells.Cell) =
    ImageOverlay(
      ImageSource.ofBytes(pngOf(BADGE, cell.overlay.argb)),
      Corner.TopStart,
      BAR_MARGIN,
      BAR_SCALE,
      cell.opacity,
    )

  private fun ImageOverlay.centreOn(frame: Size): Pair<Float, Float> {
    val core = placedOn(frame, BADGE).core(frame)
    return (core.left + core.right) / 2f to (core.top + core.bottom) / 2f
  }

  private fun letterboxed(
    source: MediaSource,
    effects: List<EffectSpec>,
  ) = Composition(
    listOf(Track(listOf(Clip(source)))),
    listOf(Crop(AspectRatio.Square, fit = Fit.Contain)) + effects,
    fill = Fill.Solid(ArgbColor(grade.fill)),
  )

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun grades(): List<Grade> {
      val fills = HdrOverlayCells.CELLS.map { it.background }.distinct()
      return listOf(HDR_CLIP to HdrTransfer.Pq, HLG_CLIP to HdrTransfer.Hlg).flatMap { (clip, transfer) ->
        fills.map { fill -> Grade(clip, transfer, fill.argb) }
      }
    }

    private const val BAR_MARGIN = 0.02f
    private const val BAR_SCALE = 0.12f
  }
}

private val SPEC = ExportSpec(heightPx = 360, hdr = HdrMode.KeepHdr)

internal const val PATCH_NOISE = 2

internal val HDR_LEVEL_SPEC = ExportSpec(heightPx = 720, hdr = HdrMode.KeepHdr)

private fun Int.hex(): String = toUInt().toString(16)
