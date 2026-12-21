package dev.jordond.filmstrip.media3

import android.graphics.Bitmap
import android.os.Build
import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.VideoPipeline
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.AndroidExportCase.Companion.CLIP_ROTATED
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.CLIP_B
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_TWO_LANE_MIN_SDK
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.media3.internal.route.RouteGrade
import dev.jordond.filmstrip.media3.internal.route.deviceGlIsSurfaceless
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.test.PREVIEW_PARITY_EXPORT_BITRATE
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import org.junit.AssumptionViolatedException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class AndroidPipelineChoiceMediaTest {
  private val readback = RouteReadback(1, Int.MAX_VALUE)
  private val frameProcessor = VideoPipeline.MultiInput
  private val fixtures = Media3ExportProbe()
  private val readbackSingle = RouteReadback(1, Int.MAX_VALUE)
  private val drawing = Media3ExportProbe(pipeline = frameProcessor) { addEffectResolver(readback.resolver) }
  private val drawingSingle =
    Media3ExportProbe(pipeline = VideoPipeline.SingleInput) { addEffectResolver(readbackSingle.resolver) }
  private val cutOnFrameProcessor = Media3ExportProbe(pipeline = frameProcessor)
  private val cutOnSingleInput = Media3ExportProbe(pipeline = VideoPipeline.SingleInput)

  @Test
  fun aDiscoveredBackendRefusesATwoClipDissolveForTheSingleInputPipeline() =
    runTest(timeout = TIMEOUT) {
      val verdict = discovered().plan(dissolve(), SPEC).shouldBeInstanceOf<Verdict.Incapable>()

      val refusal = verdict.reasons.single().shouldBeInstanceOf<FilmstripError.InvalidComposition>()
      refusal.problem shouldBe CompositionProblem.TransitionUnsupported
      refusal.message shouldBe singleInputLimit()
    }

  @Test
  fun aDiscoveredBackendRefusesAVideoLayerForTheSingleInputPipeline() =
    runTest(timeout = TIMEOUT) {
      val verdict = discovered().plan(layered(), SPEC).shouldBeInstanceOf<Verdict.Incapable>()

      val refusal = verdict.reasons.single().shouldBeInstanceOf<FilmstripError.InvalidComposition>()
      refusal.problem shouldBe CompositionProblem.BackendLimit
      refusal.message shouldBe singleInputLimit()
    }

  @Test
  fun theFrameProcessorPipelineDissolvesLikeTheSharedCodeAtTheMiddleOfTheWindow() =
    runTest(timeout = TIMEOUT) {
      needsTwoLanes()

      val plain = slotsOf(cut())
      val mixed = slotsOf(dissolve())
      val progress = transitionProgressAt(MIDDLE_SLOT, WINDOW_SLOTS, EASING)
      val outgoing = plain.getValue(MIDDLE_SLOT)
      val incoming = plain.getValue(MIDDLE_SLOT + WINDOW_LENGTH)
      val read = mixed.getValue(MIDDLE_SLOT)
      var worst = 0
      for (pixel in 0 until read.width * read.height) {
        for (channel in 0 until ReadPicture.CHANNELS) {
          val expected = dissolvedCode(outgoing.codeAt(pixel, channel), incoming.codeAt(pixel, channel), progress)
          worst = max(worst, abs(read.codeAt(pixel, channel) - expected))
        }
      }

      withClue("the mix sits $worst codes from the shared one") { worst shouldBe 0 }
    }

  @Test
  fun aPlainCutReadsTheSameOnBothPipelinesWithinTheEncoderMean() =
    runTest(timeout = TIMEOUT) {
      needsTwoLanes()
      val edit = cut()
      readback.clear()
      readbackSingle.clear()

      val single = drawingSingle.export(edit, SPEC)
      val processed = drawing.export(edit, SPEC)

      val fedSingle = readbackSingle.read().pictures
      val fedProcessed = readback.read().pictures
      withClue("the pipelines drew the same slots") {
        fedSingle.keys shouldBe fedProcessed.keys
        fedSingle.isEmpty() shouldBe false
      }
      fedSingle.forEach { (time, picture) ->
        withClue("the pictures fed to the encoder at $time") {
          picture.differences(fedProcessed.getValue(time)).worst shouldBe 0
        }
      }

      val singleFrame = drawingSingle.frame(single, SECOND_CLIP_MIDDLE)
      val processedFrame = drawing.frame(processed, SECOND_CLIP_MIDDLE)
      val apart = meanCodesApart(singleFrame, processedFrame)
      val encoderMean =
        min(
          meanCodesFrom(fedSingle.getValue(SECOND_CLIP_MIDDLE.inWholeMicroseconds), singleFrame),
          meanCodesFrom(fedProcessed.getValue(SECOND_CLIP_MIDDLE.inWholeMicroseconds), processedFrame),
        )
      withClue(
        "the encoded pipelines sit a mean of $apart codes apart, an encoder strays $encoderMean from its input",
      ) {
        apart shouldBeLessThanOrEqual encoderMean
      }
    }

  @Test
  fun aRotatedSourceKeepsItsQuarterTurnInTheContainerOnTheDefaultPipeline() =
    runTest(timeout = TIMEOUT) {
      val source = cutOnSingleInput.fixture(CLIP_ROTATED)
      val turn =
        cutOnSingleInput
          .infoOf(source)
          .video
          .shouldNotBeNull()
          .rotationDegrees
      val rotated = compositionOf { clip(source) }

      val written = cutOnSingleInput.written(rotated, ExportSpec(heightPx = 240))

      withClue("the turn was baked into the frames") { written.rotationDegrees shouldBe turn }
    }

  @Test
  fun aRotateEffectOnTheFrameProcessorPipelineIsBakedIntoTheFrames() =
    runTest(timeout = TIMEOUT) {
      needsTwoLanes()
      val turned = Composition(listOf(Track(listOf(Clip(fixtures.fixture(), effects = listOf(Rotate(degrees = 90)))))))

      val written = cutOnFrameProcessor.written(turned, ExportSpec(heightPx = 240))

      withClue("the turn stayed in the container") { written.rotationDegrees shouldBe 0 }
    }

  private fun discovered(): Filmstrip = Filmstrip {}

  private fun needsTwoLanes() {
    if (Build.VERSION.SDK_INT < MEDIA3_TWO_LANE_MIN_SDK) {
      throw AssumptionViolatedException("two pictures mix on two lanes from API $MEDIA3_TWO_LANE_MIN_SDK")
    }
  }

  private suspend fun slotsOf(edit: Composition): Map<Long, ReadPicture> {
    readback.clear()
    drawing.export(edit, SPEC_AT_RATE)
    return readback.read().pictures.mapKeys { (time, _) -> outputSlotOf(time.microseconds, RATE) }
  }

  private fun dissolve(): Composition =
    compositionOf {
      clip(fixtures.fixture(CLIP)) { trim(Duration.ZERO, LENGTH) }
      clip(fixtures.fixture(CLIP_B)) {
        trim(Duration.ZERO, LENGTH)
        transitionIn(Transition(TransitionKind.Dissolve, WINDOW, EASING))
      }
      effects(listOf(readback.spec))
    }

  private fun cut(read: Boolean = true): Composition =
    compositionOf {
      clip(fixtures.fixture(CLIP)) { trim(Duration.ZERO, LENGTH) }
      clip(fixtures.fixture(CLIP_B)) { trim(Duration.ZERO, LENGTH) }
      if (read) effects(listOf(readback.spec))
    }

  private fun layered(): Composition {
    val source = fixtures.fixture()
    return compositionOf {
      clip(source)
      track {
        placement(NormalizedRect(0.5f, 0.1f, 0.9f, 0.5f), 1f)
        clip(source)
      }
    }
  }

  private fun meanCodesFrom(
    fed: ReadPicture,
    encoded: Bitmap,
  ): Double {
    val pixels =
      IntArray(encoded.width * encoded.height).also {
        encoded.getPixels(it, 0, encoded.width, 0, 0, encoded.width, encoded.height)
      }
    withClue("the frames differ in size") {
      fed.width shouldBe encoded.width
      fed.height shouldBe encoded.height
    }
    var total = 0L
    for (i in pixels.indices) {
      val fedPixel = (encoded.height - 1 - i / encoded.width) * encoded.width + i % encoded.width
      for ((channel, shift) in SHIFTS.withIndex()) {
        total += abs(((pixels[i] shr shift) and 0xFF) - fed.codeAt(fedPixel, channel))
      }
    }
    return total.toDouble() / (pixels.size * SHIFTS.size)
  }

  private fun meanCodesApart(
    first: Bitmap,
    second: Bitmap,
  ): Double {
    val a =
      IntArray(first.width * first.height).also {
        first.getPixels(it, 0, first.width, 0, 0, first.width, first.height)
      }
    val b =
      IntArray(second.width * second.height).also {
        second.getPixels(it, 0, second.width, 0, 0, second.width, second.height)
      }
    withClue("the frames differ in size") { a.size shouldBe b.size }
    var total = 0L
    for (i in a.indices) {
      for (shift in SHIFTS) total += abs(((a[i] shr shift) and 0xFF) - ((b[i] shr shift) and 0xFF))
    }
    return total.toDouble() / (a.size * SHIFTS.size)
  }

  private companion object {
    val RATE = FrameRate.of(30)
    val LENGTH = 1.seconds
    val WINDOW = 400.milliseconds
    val EASING = Easing.EaseInOut
    val WINDOW_SLOTS = 18L..29L
    const val WINDOW_LENGTH = 12
    const val MIDDLE_SLOT = 23L
    val SECOND_CLIP_MIDDLE = 1_500.milliseconds
    val SHIFTS = intArrayOf(16, 8, 0)
    val SPEC = ExportSpec(heightPx = 240)
    val SPEC_AT_RATE =
      ExportSpec(heightPx = 180, frameRate = RATE, videoRate = VideoRate.Fixed(PREVIEW_PARITY_EXPORT_BITRATE))
  }
}

private fun singleInputLimit(): String? =
  Media3RoutePicker.SingleInput.limit(Build.VERSION.SDK_INT, RouteGrade.Sdr, null, ::deviceGlIsSurfaceless)
