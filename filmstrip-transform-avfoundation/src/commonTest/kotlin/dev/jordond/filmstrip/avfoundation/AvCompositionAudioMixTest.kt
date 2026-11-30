package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.resolve.GainSegment
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * The audio mix the lowering builds: none at unity, and a ramp per segment of each clip's gain curve
 * otherwise.
 */
@OptIn(ExperimentalForeignApi::class)
class AvCompositionAudioMixTest : AvCompositionCase() {
  @Test
  fun `builds no audio mix when every clip's curve is unity`() =
    runTest {
      val composition = threeClips()

      composition.audioMix shouldBe null
    }

  @Test
  fun `writes a flat gain below unity as a ramp across the placement`() =
    runTest {
      val first = fixture("apple_export_a.mp4")
      val gain = ResolvedGain.constant(0.5f, Duration.ZERO, 500.milliseconds)

      val composition =
        resolved(listOf(clip(first, Size(640, 360), Duration.ZERO, 500.milliseconds, gain)), 500.milliseconds)

      val ramp = composition.soleAudioParameters()?.rampAt(Duration.ZERO) ?: error("expected a volume at time zero")
      ramp.start shouldBe 0.5f
      ramp.end shouldBe 0.5f
      ramp.rangeStart shouldBe Duration.ZERO
      ramp.rangeLength shouldBe 500.milliseconds
    }

  // AVFoundation interpolates from a volume point to whatever point comes next, so a constant
  // written as a bare point slides across its own clip the moment the clip behind it sits at
  // another level. The two levels here are far enough apart for the slide to show at the middle of
  // either span.
  @Test
  fun `holds each constant clip's own level across its own span`() =
    runTest {
      val first = fixture("apple_export_a.mp4")
      val second = fixture("apple_export_b.mp4")
      val clips =
        listOf(
          clip(first, Size(640, 360), Duration.ZERO, LEADING),
          clip(
            second,
            Size(480, 270),
            Duration.ZERO,
            TRAILING,
            ResolvedGain.constant(0.4f, Duration.ZERO, TRAILING),
          ),
        )
      val leading = clips[0].gain.constant ?: error("the leading clip should carry a constant")
      val trailing = clips[1].gain.constant ?: error("the trailing clip should carry a constant")

      val composition = resolved(clips, LEADING + TRAILING)
      val parameters = composition.soleAudioParameters() ?: error("expected an audio mix")

      listOf(Duration.ZERO, 300.milliseconds, 500.milliseconds).forEach { at ->
        val ramp = parameters.rampAt(at) ?: error("expected a ramp at $at")
        ramp.start shouldBe leading
        ramp.end shouldBe leading
        ramp.rangeStart shouldBe Duration.ZERO
        ramp.rangeLength shouldBe LEADING
      }

      listOf(LEADING, 1_000.milliseconds, 1_400.milliseconds).forEach { at ->
        val ramp = parameters.rampAt(at) ?: error("expected a ramp at $at")
        ramp.start shouldBe trailing
        ramp.end shouldBe trailing
        ramp.rangeStart shouldBe LEADING
        ramp.rangeLength shouldBe TRAILING
      }
    }

  // The mapping from a curve's own time onto the composition timeline has to add the clip's
  // placement, not just carry the segment's own times across. The ramping clip sits second, behind
  // a 300ms clip, so a formula that dropped the placement, or used it in place of the segment's own
  // time, lands on the wrong instant here even though both agree at a clip's own start.
  @Test
  fun `ramps a clip's gain across the audio mix at the breakpoints its own curve holds`() =
    runTest {
      val first = fixture("apple_export_a.mp4")
      val second = fixture("apple_export_b.mp4")
      val ramp =
        ResolvedGain(
          listOf(
            GainSegment(Duration.ZERO, 400.milliseconds, 0.2f, 0.8f),
            GainSegment(400.milliseconds, 1_000.milliseconds, 0.8f, 0.3f),
          ),
        )

      val composition =
        resolved(
          listOf(
            clip(first, Size(640, 360), Duration.ZERO, 300.milliseconds),
            clip(second, Size(480, 270), Duration.ZERO, 1_000.milliseconds, ramp),
          ),
          1_300.milliseconds,
        )
      val parameters = composition.soleAudioParameters() ?: error("expected an audio mix")

      val firstLeg = parameters.rampAt(500.milliseconds) ?: error("expected a ramp at 500ms")
      firstLeg.start shouldBe 0.2f
      firstLeg.end shouldBe 0.8f
      firstLeg.rangeStart shouldBe 300.milliseconds
      firstLeg.rangeLength shouldBe 400.milliseconds

      val secondLeg = parameters.rampAt(1_000.milliseconds) ?: error("expected a ramp at 1000ms")
      secondLeg.start shouldBe 0.8f
      secondLeg.end shouldBe 0.3f
      secondLeg.rangeStart shouldBe 700.milliseconds
      secondLeg.rangeLength shouldBe 600.milliseconds
    }

  // Two envelope points pinned at the same clip time fold into a zero-length segment, which is a
  // step rather than a ramp, since AVFoundation has no ramp to hold across no time.
  @Test
  fun `writes a zero-length segment as a step rather than a ramp`() =
    runTest {
      val first = fixture("apple_export_a.mp4")
      val step =
        ResolvedGain(
          listOf(
            GainSegment(Duration.ZERO, 400.milliseconds, 1f, 1f),
            GainSegment(400.milliseconds, 400.milliseconds, 1f, 0f),
            GainSegment(400.milliseconds, 1_000.milliseconds, 0f, 0f),
          ),
        )

      val composition =
        resolved(listOf(clip(first, Size(640, 360), Duration.ZERO, 1_000.milliseconds, step)), 1_000.milliseconds)
      val parameters = composition.soleAudioParameters() ?: error("expected an audio mix")

      parameters.rampAt(200.milliseconds)?.start shouldBe 1f
      val afterStep = parameters.rampAt(700.milliseconds) ?: error("expected a volume after the step")
      afterStep.start shouldBe 0f
      afterStep.end shouldBe 0f
    }

  private companion object {
    // Two spans of unequal length, both whole numbers of ticks at the backend's timescale, so a
    // ramp read back off AVFoundation matches what was written rather than a rounding of it.
    val LEADING = 600.milliseconds
    val TRAILING = 900.milliseconds
  }
}
