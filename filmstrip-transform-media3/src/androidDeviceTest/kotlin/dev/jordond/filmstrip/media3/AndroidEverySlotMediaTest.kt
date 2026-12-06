package dev.jordond.filmstrip.media3

import android.graphics.Bitmap
import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.geometry.Scale
import dev.jordond.filmstrip.effects.overlay.TextOverlay
import dev.jordond.filmstrip.effects.overlay.fade
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.Anchor
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.HDR_CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.test.NtscClip
import dev.jordond.filmstrip.test.PREVIEW_PARITY_EXPORT_BITRATE
import dev.jordond.filmstrip.test.assumeDecodesTenBitHevc
import dev.jordond.filmstrip.test.assumeEncodesHdr
import dev.jordond.filmstrip.test.eightBitFrameAt
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class AndroidEverySlotMediaTest {
  private val probe = Media3ExportProbe()
  private val engine =
    media3ExportEngine(
      ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build(),
      routes = Media3RoutePicker.Device,
    )

  @Test
  fun aSourceSlowerThanTheOutputWritesEverySlot() =
    runTest(timeout = TIMEOUT) {
      assertEverySlot(listOf(Clip(probe.fixture(CLIP_24FPS))), gridSpec(FrameRate.of(30)))
    }

  @Test
  fun aSourceSlowerByLessThanOneFrameInFiveWritesEverySlot() =
    runTest(timeout = TIMEOUT) {
      assertEverySlot(listOf(Clip(probe.fixture(CLIP_24FPS))), gridSpec(FrameRate.of(OFF_GRID_RATE)))
    }

  @Test
  fun aSlowerClipAfterAFasterOneWritesEverySlotOfBoth() =
    runTest(timeout = TIMEOUT) {
      val clips = listOf(Clip(probe.fixture(CLIP)), Clip(probe.fixture(CLIP_24FPS)))

      assertEverySlot(clips, gridSpec(FrameRate.of(30)))
    }

  @Test
  fun aClipSlowedToHalfWritesEverySlot() =
    runTest(timeout = TIMEOUT) {
      assertEverySlot(listOf(Clip(probe.fixture(CLIP), speed = ClipSpeed.Constant(0.5))), gridSpec(FrameRate.of(30)))
    }

  @Test
  fun aRampedClipWritesEverySlotWithTheFrameItsStepsReach() =
    runTest(timeout = TIMEOUT) {
      val ramp =
        ClipSpeed.Ramp(listOf(SpeedPoint(Duration.ZERO, 1.0), SpeedPoint(1.seconds, 0.25), SpeedPoint(2.seconds, 1.0)))
      assertEverySlot(listOf(Clip(probe.fixture(CLIP), speed = ramp)), gridSpec(FrameRate.of(30)))
    }

  @Test
  fun aClipSlowedInTheMiddleOfTheRangeWritesEverySlot() =
    runTest(timeout = TIMEOUT) {
      assertEverySlot(listOf(Clip(probe.fixture(CLIP), speed = ClipSpeed.Constant(0.7))), gridSpec(FrameRate.of(30)))
    }

  @Test
  fun aTrimmedSlowedClipOpensOnItsTrimStartAndFillsEverySlot() =
    runTest(timeout = TIMEOUT) {
      val clip =
        Clip(
          probe.fixture(CLIP_24FPS),
          TimeRange.of(500.milliseconds, 1_500.milliseconds),
          speed = ClipSpeed.Constant(0.5),
        )

      assertEverySlot(listOf(clip), gridSpec(FrameRate.of(30)))
    }

  @Test
  fun aSourceFasterThanTheOutputStillWritesOneFramePerSlot() =
    runTest(timeout = TIMEOUT) {
      assertEverySlot(listOf(Clip(probe.fixture(CLIP))), gridSpec(FrameRate.of(15)))
    }

  @Test
  fun aClipSpedUpStillWritesOneFramePerSlot() =
    runTest(timeout = TIMEOUT) {
      assertEverySlot(listOf(Clip(probe.fixture(CLIP), speed = ClipSpeed.Constant(2.0))), gridSpec(FrameRate.of(30)))
    }

  @Test
  fun aSlowedTenBitClipWritesEverySlot() =
    runTest(timeout = TIMEOUT) {
      assumeDecodesTenBitHevc()
      probe.filmstrip.assumeEncodesHdr()
      val edit = Composition(listOf(Track(listOf(Clip(probe.fixture(HDR_CLIP), speed = ClipSpeed.Constant(0.5))))))

      assertSampleOnEverySlot(edit, ExportSpec(heightPx = 240, frameRate = FrameRate.of(30)))
    }

  @Test
  fun aBlurredFillOverASlowedClipWritesEverySlot() =
    runTest(timeout = TIMEOUT) {
      val clip = Clip(probe.fixture(CLIP), speed = ClipSpeed.Constant(0.5), effects = listOf(Scale(heightPx = 120)))
      val edit = Composition(listOf(Track(listOf(clip))), fill = Fill.Blurred(radius = 0.05f, dim = 0f))

      assertSampleOnEverySlot(edit, ExportSpec(heightPx = 240, frameRate = FrameRate.of(30)))
    }

  @Test
  fun aFadingCaptionOverASlowedClipWritesEverySlot() =
    runTest(timeout = TIMEOUT) {
      val caption = TextOverlay(text = "HELD", anchor = Anchor.Center, animation = fade(inDuration = 1.seconds))
      val edit =
        Composition(
          listOf(Track(listOf(Clip(probe.fixture(CLIP), speed = ClipSpeed.Constant(0.25))))),
          effects = listOf(caption),
        )

      assertSampleOnEverySlot(edit, ExportSpec(heightPx = 240, frameRate = FrameRate.of(30)))
    }

  @Test
  fun aSampleHeldForSecondsWritesEverySlotOfItsHold() =
    runTest(timeout = TIMEOUT) {
      val slow = retimeSamples(probe.fixtureFile(CLIP), File(probe.context.cacheDir, "one_a_second.mp4"), 1.seconds)
      val clip =
        Clip(MediaSource.ofPath(slow.path), TimeRange.of(Duration.ZERO, 2.seconds), speed = ClipSpeed.Constant(0.1))

      assertEverySlot(listOf(clip), gridSpec(FrameRate.of(30)))
    }

  @Test
  fun aSixtyFramesASecondSourceWritesOneFramePerSlot() =
    runTest(timeout = TIMEOUT) {
      val fast = retimeSamples(probe.fixtureFile(CLIP), File(probe.context.cacheDir, "sixty.mp4"), 1.seconds / 60)

      assertEverySlot(listOf(Clip(MediaSource.ofPath(fast.path))), gridSpec(FrameRate.of(30)))
    }

  @Test
  fun aSixtyFramesASecondSourceSpedUpWritesOneFramePerSlotWithMixedDrops() =
    runTest(timeout = TIMEOUT) {
      val fast = retimeSamples(probe.fixtureFile(CLIP), File(probe.context.cacheDir, "sixty.mp4"), 1.seconds / 60)

      assertEverySlot(
        listOf(Clip(MediaSource.ofPath(fast.path), speed = ClipSpeed.Constant(1.5))),
        gridSpec(FrameRate.of(30)),
      )
    }

  @Test
  fun aWholeRateSourceAtAnNtscRateWritesTheNearestFrameOnEverySlot() =
    runTest(timeout = TIMEOUT) {
      listOf(FrameRate.ntsc(30), FrameRate.ntsc(24)).forEach { rate ->
        assertEverySlot(listOf(Clip(probe.fixture(CLIP))), gridSpec(rate))
      }
    }

  @Test
  fun aSixtyFramesASecondSourceAtAnNtscRateWritesTheNearestFrameOnEverySlot() =
    runTest(timeout = TIMEOUT) {
      val fast = retimeSamples(probe.fixtureFile(CLIP), File(probe.context.cacheDir, "sixty.mp4"), 1.seconds / 60)

      assertEverySlot(listOf(Clip(MediaSource.ofPath(fast.path))), gridSpec(FrameRate.ntsc(30)))
    }

  @Test
  fun aCutBetweenTwoNtscSlotsWritesTheNearestFrameOnEverySlotOfBoth() =
    runTest(timeout = TIMEOUT) {
      val clips =
        listOf(
          Clip(probe.fixture(CLIP), TimeRange.of(Duration.ZERO, 1_010.milliseconds)),
          Clip(probe.fixture(CLIP_24FPS), TimeRange.of(Duration.ZERO, 1.seconds)),
        )

      assertEverySlot(clips, gridSpec(FrameRate.ntsc(30)))
    }

  @Test
  fun aClipSpedUpAtAnNtscRateWritesTheNearestFrameOnEverySlot() =
    runTest(timeout = TIMEOUT) {
      assertEverySlot(listOf(Clip(probe.fixture(CLIP), speed = ClipSpeed.Constant(2.0))), gridSpec(FrameRate.ntsc(24)))
    }

  @Test
  fun anNtscSourceExportsOnItsOwnGrid() =
    runTest(timeout = TIMEOUT) {
      val edit = Composition(listOf(Track(listOf(Clip(probe.fixture(NtscClip.FILE_NAME))))))
      val plan = probe.plan(edit, ExportSpec(heightPx = HALF_HEIGHT))
      plan.path shouldBe ExportPath.Transcode
      plan.output.frameRate shouldBe NtscClip.RATE

      val file = probe.export(plan)
      val written = probe.infoOf(MediaSource.ofPath(file.path)).video.shouldNotBeNull()

      written.frameRate shouldBe NtscClip.RATE
      val slots = outputSlotsOf(TimeRange.of(Duration.ZERO, NtscClip.DURATION), NtscClip.RATE).toList()
      assertOnTheSlots(videoSampleTimes(file), slots, NtscClip.RATE)
    }

  private suspend fun assertEverySlot(
    clips: List<Clip>,
    spec: ExportSpec,
  ) {
    val rate = checkNotNull(spec.frameRate)
    val edit = Composition(listOf(Track(clips)))
    val laid = lowered(edit, spec).single().clips
    val file = assertSampleOnEverySlot(edit, spec)

    val bands = mutableMapOf<Pair<File, Duration>, List<Triple<Int, Int, Int>>>()

    fun bandOf(
      video: File,
      at: Duration,
    ): List<Triple<Int, Int, Int>> = bands.getOrPut(video to at) { eightBitFrameAt(video, at).band() }

    laid.forEach { clip ->
      val source = File((clip.source as MediaSource.Path).path)
      val samples = videoSampleTimes(source)
      outputSlotsOf(clip.span, rate).forEach { slot ->
        val time = sourceTimeOfSlot(clip.start, clip.span.start, clip.speed, slot, rate, clip.runStart)
        val shown = checkNotNull(nearestSourceFrame(samples, time))
        val written = eightBitFrameAt(file, outputSlotTime(slot, rate)).band()
        val expected = spread(written, bandOf(source, samples[shown]))
        val others = listOfNotNull(samples.getOrNull(shown - 1), samples.getOrNull(shown + 1))
        withClue("slot $slot does not show the sample at ${samples[shown]}") {
          others.forEach { other ->
            val apart = spread(written, bandOf(source, other))
            withClue("it reads $expected from it and $apart from the sample at $other") {
              expected shouldBeLessThan apart
            }
          }
        }
      }
    }
  }

  private suspend fun assertSampleOnEverySlot(
    edit: Composition,
    spec: ExportSpec,
  ): File {
    val rate = checkNotNull(spec.frameRate)
    val resolved = lowered(edit, spec)
    val slots = resolved.single().clips.flatMap { outputSlotsOf(it.span, rate).toList() }
    val file = probe.export(probe.plan(edit, spec))

    assertOnTheSlots(videoSampleTimes(file), slots, rate)
    return file
  }

  private suspend fun lowered(
    composition: Composition,
    spec: ExportSpec,
  ): List<ResolvedTrack> =
    when (val result = engine.resolve(composition, spec)) {
      is ResolveResult.Resolved -> {
        result.composition.tracks
      }
      is ResolveResult.Refused -> {
        throw AssertionError("the edit would not lower: ${result.error.message}")
      }
    }

  private fun gridSpec(frameRate: FrameRate) =
    ExportSpec(heightPx = 240, frameRate = frameRate, videoRate = VideoRate.Fixed(PREVIEW_PARITY_EXPORT_BITRATE))

  private fun Bitmap.band(): List<Triple<Int, Int, Int>> = FRAME_ACROSS.map { averageAt(it, MOVING_BAND) }

  private fun spread(
    a: List<Triple<Int, Int, Int>>,
    b: List<Triple<Int, Int, Int>>,
  ): Int = a.zip(b).sumOf { (one, other) -> distance(one, other) }

  private companion object {
    const val CLIP_24FPS = "android_export_24fps.mp4"
    const val OFF_GRID_RATE = 25
    const val HALF_HEIGHT = 120
    const val MOVING_BAND = 0.8f
    val FRAME_ACROSS = (0..15).map { it / 15f }
  }
}
