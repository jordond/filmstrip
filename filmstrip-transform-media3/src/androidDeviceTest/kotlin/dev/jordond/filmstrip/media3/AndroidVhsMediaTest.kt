package dev.jordond.filmstrip.media3

import android.graphics.Bitmap
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.SMPTE_C_PRIMARIES
import dev.jordond.filmstrip.color.sdSourceDisplayed
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.filters.betamax.Betamax
import dev.jordond.filmstrip.effects.filters.filters
import dev.jordond.filmstrip.effects.filters.hi8.Hi8
import dev.jordond.filmstrip.effects.filters.tape.TapeLook
import dev.jordond.filmstrip.effects.filters.tape.TapePictureParams
import dev.jordond.filmstrip.effects.filters.tape.TapePictureSignal
import dev.jordond.filmstrip.effects.filters.vhs.Vhs
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.HDR_CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.test.CODE_PATCH
import dev.jordond.filmstrip.test.writeAtomically
import dev.jordond.filmstrip.transform.internal.geometry.placementOf
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.math.abs
import kotlin.test.Test

class AndroidVhsMediaTest {
  private val probe = Media3ExportProbe { filters() }
  private val rendered = RenderedFrames(probe.context)

  @Test
  fun aCompositionVhsReachesTheBars() =
    runTest(timeout = TIMEOUT) {
      val vhs = Vhs()
      val crop = Crop(AspectRatio.Square, fit = Fit.Contain)

      val taped = greyOfBar(barsEdit(Clip(probe.fixture()), listOf(crop, vhs)))
      val plain = greyOfBar(barsEdit(Clip(probe.fixture()), listOf(crop)))

      taped - plain shouldBeGreaterThan halfLift(vhs)
    }

  @Test
  fun aCompositionBetamaxAndHi8ReachTheBars() =
    runTest(timeout = TIMEOUT) {
      val crop = Crop(AspectRatio.Square, fit = Fit.Contain)
      val plain = greyOfBar(barsEdit(Clip(probe.fixture()), listOf(crop)))

      listOf(Betamax(), Hi8()).forEach { look ->
        val taped = greyOfBar(barsEdit(Clip(probe.fixture()), listOf(crop, look)))

        withClue(look.id) { taped - plain shouldBeGreaterThan halfLift(look) }
      }
    }

  @Test
  fun aClipVhsLeavesTheCompositionBarsAlone() =
    runTest(timeout = TIMEOUT) {
      val vhs = Vhs()
      val crop = Crop(AspectRatio.Square, fit = Fit.Contain)

      val taped = greyOfBar(barsEdit(Clip(probe.fixture(), effects = listOf(vhs)), listOf(crop)))
      val plain = greyOfBar(barsEdit(Clip(probe.fixture()), listOf(crop)))

      abs(taped - plain) shouldBeLessThan halfLift(vhs)
    }

  @Test
  fun aClipVhsMovesThePictureIntoACanvasBarAndLeavesTheFillAlone() =
    runTest(timeout = TIMEOUT) {
      assertCanvasRead(Fill.Solid(BAR_FILL), Fill.Solid(BAR_FILL))
    }

  @Test
  fun aClipVhsLeavesABlurredFillsCanvasBarsBlackAndMovesThePictureOverThem() =
    runTest(timeout = TIMEOUT) {
      assertCanvasRead(Fill.Blurred(), Fill.Solid(BLACK))
    }

  @Test
  fun anOverlayAtTheSameScopeStaysClean() =
    runTest(timeout = TIMEOUT) {
      val vhs = Vhs()
      val swatch = swatchOverlay()
      val taped = Composition(listOf(Track(listOf(Clip(probe.fixture())))), listOf(swatch, vhs))
      val plain = Composition(listOf(Track(listOf(Clip(probe.fixture())))), listOf(swatch))

      abs(greyOfSwatch(taped) - greyOfSwatch(plain)) shouldBeLessThan halfLift(vhs)
    }

  @Test
  fun aClipOverlayUnderACompositionVhsIsBurned() =
    runTest(timeout = TIMEOUT) {
      val vhs = Vhs()
      val swatch = swatchOverlay()
      val clip = Clip(probe.fixture(), effects = listOf(swatch))
      val taped = Composition(listOf(Track(listOf(clip))), listOf(vhs))
      val plain = Composition(listOf(Track(listOf(clip))))

      abs(greyOfSwatch(taped) - greyOfSwatch(plain)) shouldBeGreaterThan halfLift(vhs)
    }

  @Test
  fun aToneMappedHdrSourceExportsUnderAVhs() =
    runTest(timeout = TIMEOUT) {
      assumeTrue("this device has no ten-bit HEVC decoder, which is every emulator", decodesTenBitHevc())
      val edit = Composition(listOf(Track(listOf(Clip(probe.fixture(HDR_CLIP))))), listOf(Vhs()))

      val finished = probe.finish(probe.plan(edit))

      finished.adjustments.any { it.kind == AdjustmentKind.HdrToneMapped } shouldBe true
    }

  @Test
  fun aVhsOnAnSdClipReadsTheSignalOverTheClipsCorrectedColourAtBothScopes() =
    runTest(timeout = TIMEOUT) {
      val source = File(probe.context.cacheDir, "vhs-sd.mp4")
      probe.writeBarsClip(source, SOURCE.width, SOURCE.height, SD_FLAT, MediaFormat.COLOR_STANDARD_BT601_NTSC)
      val stored = sampledFirstFrame(source).rgbAt(0.5f, 0.5f).map { it / MAX_CODE }.toDoubleArray()
      val shown = sdSourceDisplayed(stored, SMPTE_C_PRIMARIES)
      withClue("the correction has to be wider than the tolerance, ${stored.toList()} to ${shown.toList()}") {
        abs(shown[0] - stored[0]) * MAX_CODE shouldBeGreaterThan SD_CODES
      }
      val vhs = Vhs(intensity = 0.5f)
      val clip = Clip(MediaSource.ofPath(source.path))
      mapOf(
        "clip" to Composition(listOf(Track(listOf(Clip(MediaSource.ofPath(source.path), effects = listOf(vhs)))))),
        "composition" to Composition(listOf(Track(listOf(clip))), listOf(vhs)),
      ).forEach { (scope, edit) ->
        val plan = probe.plan(edit, ExportSpec())
        val finished = probe.finish(plan)
        val written = probe.writtenBy(finished)
        val size = plan.output.size
        val primaries = written.primariesFrom(finished)
        withClue("$scope scope writes BT.709 or reports the retag, file matrix ${written.matrix}") {
          primaries shouldBe BT709
        }
        val points = SD_GRID.flatMap { fx -> SD_GRID.map { fy -> fx to fy } }
        val read =
          points
            .map { (fx, fy) ->
              sdSourceDisplayed(written.rgbAt(fx, fy).signal(), primaries)
            }.meanOfChannels()
        val wanted =
          points
            .map { (fx, fy) ->
              val row = TapePictureSignal.virtualRow((size.height * fy).toInt(), size.height)
              val x = ((size.width * fx).toInt() + 0.5) / size.width
              val tick = TapePictureSignal.tickAt(0.0)
              TapePictureSignal.pixelAt(x, row, tick, vhs.seed, size.width, TapePictureParams.of(vhs)) { shown }
            }.meanOfChannels()
        read.indices.forEach { channel ->
          withClue("API ${Build.VERSION.SDK_INT} $scope scope read ${read.toList()} against ${wanted.toList()}") {
            abs(read[channel] - wanted[channel]) * MAX_CODE shouldBeLessThan SD_CODES
          }
        }
      }
    }

  private fun Triple<Int, Int, Int>.signal(): DoubleArray =
    doubleArrayOf(first / MAX_CODE, second / MAX_CODE, third / MAX_CODE)

  private fun List<DoubleArray>.meanOfChannels(): DoubleArray =
    DoubleArray(first().size) { c -> map { it[c] }.average() }

  private fun barsEdit(
    clip: Clip,
    effects: List<EffectSpec>,
  ) = Composition(listOf(Track(listOf(clip))), effects, fill = Fill.Solid(BLACK))

  private suspend fun assertCanvasRead(
    fill: Fill,
    plainFill: Fill,
  ) {
    val vhs = Vhs(intensity = 0.5f)
    val crop = Crop(WIDE_CANVAS, fit = Fit.Contain)
    val edit = { effects: List<EffectSpec>, over: Fill ->
      Composition(listOf(Track(listOf(Clip(probe.fixture(), effects = effects)))), fill = over)
    }
    val spec = ExportSpec()
    val taped = edit(listOf(crop, vhs), fill)
    val bare = edit(listOf(crop), plainFill)
    val plan = probe.plan(taped, spec)
    val written = probe.writtenBy(probe.finish(plan))
    val plain = probe.writtenBy(probe.finish(probe.plan(bare, spec)))
    val content = placementOf(SOURCE, listOf(listOf(crop)), plan.output.size).drawnRect
    val height = plan.output.size.height
    val y = 1f - (CODE_PATCH / 2).toFloat() / height
    val shiftAt = { fromBottom: Int ->
      val row = TapePictureSignal.virtualRow(height - fromBottom, height)
      TapePictureSignal.rowShift(vhs.seed, TapePictureSignal.tickAt(0.0), row, TapePictureParams.of(vhs)).toFloat()
    }
    val least = shiftAt(CODE_PATCH)
    val most = shiftAt(1)
    withClue("the head band has to reach into the bar for this to tell, $least on a $height row frame") {
      (least > MIN_SHIFT) shouldBe true
    }

    val movedIn = written.rgbAt(content.right + least / 2, y)
    val movedPlain = plain.rgbAt(content.right + least / 2, y)
    withClue("picture moved into the right bar read $movedIn against $movedPlain") {
      movedIn.widestGapTo(movedPlain) shouldBeGreaterThan PICTURE_APART
    }
    val drawn = rendered.frameAt(taped, spec).rgbAt(content.left + least / 2, y)
    val drawnPlain = rendered.frameAt(bare, spec).rgbAt(content.right + least / 2, y)
    withClue("the chain drew the start of the picture's own rect $drawn against $drawnPlain") {
      drawn.widestGapTo(drawnPlain).toDouble() shouldBeLessThan RENDER_CODES
    }
    val clear =
      mapOf(
        "past the moved picture" to Pair(content.right + most + MIN_SHIFT, y),
        "a bar on a row with no head band" to Pair(content.right + least / 2, 0.5f),
      )
    clear.forEach { (what, at) ->
      val read = written.rgbAt(at.first, at.second)
      val wanted = plain.rgbAt(content.right + least / 2, at.second)
      withClue("$what read $read against $wanted") {
        abs(read.mean() - wanted.mean()) shouldBeLessThan halfLift(vhs)
      }
    }
  }

  private suspend fun greyOfBar(edit: Composition): Double = probe.written(edit).rgbAt(0.5f, BAR_MIDDLE).mean()

  private suspend fun greyOfSwatch(edit: Composition): Double = probe.written(edit).rgbAt(SWATCH_FX, SWATCH_FY).mean()

  private fun halfLift(look: TapeLook): Double = TapePictureParams.of(look).lift * MAX_CODE / 2

  private fun Triple<Int, Int, Int>.mean(): Double = (first + second + third) / 3.0

  private fun Triple<Int, Int, Int>.widestGapTo(other: Triple<Int, Int, Int>): Int =
    maxOf(abs(first - other.first), abs(second - other.second), abs(third - other.third))

  private fun swatchOverlay(): ImageOverlay {
    val file = File(probe.context.cacheDir, "vhs-swatch.png")
    if (!file.exists()) {
      val bitmap = Bitmap.createBitmap(SWATCH_PX, SWATCH_PX, Bitmap.Config.ARGB_8888)
      bitmap.eraseColor(SWATCH_COLOR)
      file.writeAtomically { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    return ImageOverlay(ImageSource.ofPath(file.path), Corner.TopStart, scale = SWATCH_SCALE)
  }

  private fun decodesTenBitHevc(): Boolean {
    val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, 1280, 720)
    format.setInteger(MediaFormat.KEY_PROFILE, HEVC_MAIN_10)
    return MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format) != null
  }

  private companion object {
    val BLACK = ArgbColor(0xFF000000)
    const val SWATCH_COLOR = 0xFF202020.toInt()
    const val SWATCH_PX = 64
    const val SWATCH_SCALE = 0.3f
    const val SWATCH_FX = 0.15f
    const val SWATCH_FY = 0.2f
    const val BAR_MIDDLE = 0.1f
    const val HEVC_MAIN_10 = 2
    val WIDE_CANVAS = AspectRatio(3, 1)
    val BAR_FILL = ArgbColor(0xFF2F4F6F)
    const val MIN_SHIFT = 0.01f
    val SOURCE = Size(640, 360)

    const val MAX_CODE = 255.0
    const val BT709 = 1

    const val SD_CODES = 4.0
    val SD_GRID = listOf(0.4f, 0.45f, 0.5f, 0.55f, 0.6f)

    val SD_FLAT = listOf(floatArrayOf(0.2f, 0.65f, 0.25f))

    const val PICTURE_APART = 16
  }
}
