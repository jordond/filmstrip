package dev.jordond.filmstrip.media3

import android.graphics.Bitmap
import android.os.Build
import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.VideoPipeline
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_TWO_LANE_MIN_SDK
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.test.PREVIEW_PARITY_EXPORT_BITRATE
import dev.jordond.filmstrip.test.eightBitFrameAt
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeLessThan
import kotlinx.coroutines.test.runTest
import org.junit.AssumptionViolatedException
import java.io.File
import kotlin.math.roundToInt
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class AndroidLaneEverySlotMediaTest {
  private val probe = Media3ExportProbe(pipeline = VideoPipeline.MultiInput)
  private val engine =
    media3ExportEngine(
      ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build(),
      routes = Media3RoutePicker.TwoInputOnly,
    )

  @BeforeTest
  fun needsTheRoute() {
    if (Build.VERSION.SDK_INT < MEDIA3_TWO_LANE_MIN_SDK) {
      throw AssumptionViolatedException("two pictures mix on two lanes from API $MEDIA3_TWO_LANE_MIN_SDK")
    }
  }

  @Test
  fun wholeRateSourcesShowTheNearestFrameOnEverySlot() =
    runTest(timeout = TIMEOUT) {
      assertEverySlot(listOf(clip(CLIP, 100), clip(CLIP, 200), clip(CLIP, 300)), RATE)
    }

  @Test
  fun aSlowerSourceBetweenTwoDissolvesShowsTheNearestFrameOnEverySlot() =
    runTest(timeout = TIMEOUT) {
      assertEverySlot(listOf(clip(CLIP, 100), clip(CLIP_24FPS, 200), clip(CLIP, 300)), RATE)
    }

  @Test
  fun aSlowerSourceEndingTheFirstLaneHoldsItsLastFrameToTheEnd() =
    runTest(timeout = TIMEOUT) {
      assertEverySlot(listOf(clip(CLIP_24FPS, 100), clip(CLIP, 200), clip(CLIP_24FPS, 300)), RATE)
    }

  @Test
  fun aSlowedClipEndingTheSecondLaneHoldsItsLastFrameToTheEnd() =
    runTest(timeout = TIMEOUT) {
      assertEverySlot(listOf(clip(CLIP, 100), clip(CLIP, 200, ClipSpeed.Constant(0.5))), RATE)
    }

  @Test
  fun aClipSlowedToAQuarterInsideADissolveShowsTheNearestFrameOnEverySlot() =
    runTest(timeout = TIMEOUT) {
      assertEverySlot(listOf(clip(CLIP, 100), clip(CLIP, 200, ClipSpeed.Constant(0.25)), clip(CLIP, 300)), RATE)
    }

  @Test
  fun aDissolveOnAnNtscGridShowsTheNearestFrameOnEverySlot() =
    runTest(timeout = TIMEOUT) {
      assertEverySlot(listOf(clip(CLIP, 100), clip(CLIP_24FPS, 200), clip(CLIP, 300)), FrameRate.ntsc(30))
    }

  @Test
  fun aFasterSourceSkippingFramesShowsTheNearestFrameOnEverySlot() =
    runTest(timeout = TIMEOUT) {
      assertEverySlot(listOf(clip(CLIP, 100), clip(CLIP_24FPS, 200), clip(CLIP, 300)), FrameRate.of(24))
    }

  @Test
  fun aTallExportOfMixedRatesWithDissolvesWritesASampleOnEverySlot() =
    runTest(timeout = TIMEOUT) {
      val edit =
        compositionOf {
          frame(OutputFrame.Aspect(AspectRatio(9, 16)))
          listOf(CLIP, CLIP_24FPS, CLIP, CLIP_24FPS).forEachIndexed { index, name ->
            clip(probe.fixture(name)) {
              val from = 100.milliseconds * (index + 1)
              trim(from, from + LENGTH)
              if (index > 0) transitionIn(TransitionKind.Dissolve, WINDOW)
            }
          }
        }
      val spec = ExportSpec(heightPx = TALL_HEIGHT, frameRate = RATE, hdr = HdrMode.ToneMapToSdr)
      val slots = lowered(edit, spec).flatMap { outputSlotsOf(it.span, RATE).toList() }.distinct().sorted()

      assertOnTheSlots(videoSampleTimes(probe.export(probe.plan(edit, spec))), slots, RATE)
    }

  private fun clip(
    name: String,
    fromMs: Int,
    speed: ClipSpeed = ClipSpeed.Constant(1.0),
  ): Clip {
    val from = fromMs.milliseconds
    return Clip(probe.fixture(name), TimeRange.of(from, from + LENGTH), speed = speed)
  }

  private suspend fun assertEverySlot(
    clips: List<Clip>,
    rate: FrameRate,
  ) {
    val dissolved =
      clips.mapIndexed { index, clip ->
        if (index == 0) clip else clip.withTransitionIn(Transition(TransitionKind.Dissolve, WINDOW))
      }
    val edit = Composition(listOf(Track(dissolved)))
    val spec = ExportSpec(heightPx = 240, frameRate = rate, videoRate = VideoRate.Fixed(PREVIEW_PARITY_EXPORT_BITRATE))
    val laid = lowered(edit, spec)
    val slots = laid.flatMap { outputSlotsOf(it.span, rate).toList() }.distinct().sorted()
    val file = probe.export(probe.plan(edit, spec))
    assertOnTheSlots(videoSampleTimes(file), slots, rate)

    val bands = mutableMapOf<Pair<File, Duration>, List<Triple<Int, Int, Int>>>()

    fun bandOf(
      video: File,
      at: Duration,
    ) = bands.getOrPut(video to at) { eightBitFrameAt(video, at).band() }

    fun sidesAt(slot: Long): List<Side> =
      laid
        .filter { slot in outputSlotsOf(it.span, rate) }
        .map { clip ->
          val source = File((clip.source as MediaSource.Path).path)
          val samples = videoSampleTimes(source)
          val time = sourceTimeOfSlot(clip.start, clip.span.start, clip.speed, slot, rate, clip.runStart)
          val shown = checkNotNull(nearestSourceFrame(samples, time))
          Side(clip, source, samples, shown)
        }

    slots.forEach { slot ->
      val sides = sidesAt(slot)
      val incoming =
        sides
          .last()
          .clip.transitionIn
          ?.takeIf { sides.size > 1 }
      val progress = incoming?.let { transitionProgressAt(slot, it.slots, it.easing) }
      val weights = if (progress == null) listOf(1.0) else listOf(1 - progress, progress)
      val written = eightBitFrameAt(file, outputSlotTime(slot, rate)).band()
      val expected = mix(sides.map { bandOf(it.source, it.samples[it.shown]) }, weights)
      sides.forEachIndexed { index, side ->
        if (weights[index] < DOMINANT) return@forEachIndexed
        listOfNotNull(side.samples.getOrNull(side.shown - 1), side.samples.getOrNull(side.shown + 1)).forEach { other ->
          val swapped =
            mix(
              sides.mapIndexed { at, it ->
                bandOf(
                  it.source,
                  if (at ==
                    index
                  ) {
                    other
                  } else {
                    it.samples[it.shown]
                  },
                )
              },
              weights,
            )
          withClue("slot $slot side $index should show the sample at ${side.samples[side.shown]}, not $other") {
            spread(written, expected) shouldBeLessThan spread(written, swapped)
          }
        }
      }
    }
  }

  private suspend fun lowered(
    composition: Composition,
    spec: ExportSpec,
  ): List<ResolvedClip> =
    when (val result = engine.resolve(composition, spec)) {
      is ResolveResult.Resolved -> {
        result.composition.tracks
          .first()
          .clips
      }
      is ResolveResult.Refused -> {
        throw AssertionError("the edit would not lower: ${result.error.message}")
      }
    }

  private fun mix(
    bands: List<List<Triple<Int, Int, Int>>>,
    weights: List<Double>,
  ): List<Triple<Int, Int, Int>> =
    bands.first().indices.map { at ->
      fun channel(pick: (Triple<Int, Int, Int>) -> Int) =
        bands.indices.sumOf { pick(bands[it][at]) * weights[it] }.roundToInt()
      Triple(channel { it.first }, channel { it.second }, channel { it.third })
    }

  private fun Bitmap.band(): List<Triple<Int, Int, Int>> = FRAME_ACROSS.map { averageAt(it, MOVING_BAND) }

  private fun spread(
    a: List<Triple<Int, Int, Int>>,
    b: List<Triple<Int, Int, Int>>,
  ): Int = a.zip(b).sumOf { (one, other) -> distance(one, other) }

  private class Side(
    val clip: ResolvedClip,
    val source: File,
    val samples: List<Duration>,
    val shown: Int,
  )

  private companion object {
    const val CLIP_24FPS = "android_export_24fps.mp4"
    const val MOVING_BAND = 0.8f
    const val TALL_HEIGHT = 1920
    const val DOMINANT = 0.5
    val RATE = FrameRate.of(30)
    val LENGTH = 1.seconds
    val WINDOW = 400.milliseconds
    val FRAME_ACROSS = (0..15).map { it / 15f }
  }
}
