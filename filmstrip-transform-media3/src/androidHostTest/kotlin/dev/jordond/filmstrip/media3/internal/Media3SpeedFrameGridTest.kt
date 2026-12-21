package dev.jordond.filmstrip.media3.internal

import androidx.media3.common.C
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.SpeedProviderUtil.SpeedProviderMapper
import dev.jordond.filmstrip.edit.CLIP_SPEED_RANGE
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.edit.sourceLengthOf
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.transform.internal.speedStepsOf
import io.kotest.assertions.withClue
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.longs.shouldBeInRange
import io.kotest.matchers.shouldBe
import io.mockk.every
import kotlin.math.absoluteValue
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class Media3SpeedFrameGridTest : Media3FrameGridCase() {
  @Test
  fun `an item at speed one plays its last frame at speed one`() {
    val clip = clip(source = "clip0.mp4", length = 2.seconds, at = Duration.ZERO, start = Duration.ZERO)

    val item =
      composition(listOf(clip), frameRate = FrameRate.of(30))
        .lower(clip to sourceEndingAt(2.seconds))
        .first()
        .editedMediaItems
        .single()

    val pace = item.speedProvider
    val starts = generateSequence(0L) { pace.getNextSpeedChangeTimeUs(it).takeIf { next -> next != C.TIME_UNSET } }
    starts.toList().forEach { start ->
      withClue(
        "the stretch at $start us",
      ) { pace.getSpeed(start).toDouble() shouldBe (1.0 plusOrMinus SPEED_ONE_SLACK) }
    }
    pace.getSpeed(sampleBefore(2.seconds).inWholeMicroseconds).toDouble() shouldBe (1.0 plusOrMinus SPEED_ONE_SLACK)
    pace.getNextSpeedChangeTimeUs(sampleBefore(2.seconds).inWholeMicroseconds) shouldBe C.TIME_UNSET
  }

  @Test
  fun `an item at speed runs for the slots of its output length`() {
    SPEEDS.forEach { speed ->
      val clip =
        clip(source = "clip0.mp4", length = 3.seconds, at = Duration.ZERO, start = Duration.ZERO, speed = speed)

      val item =
        composition(listOf(clip), frameRate = FrameRate.of(30))
          .lower()
          .first()
          .editedMediaItems
          .single()

      val length = slotLengthUs(clip, FrameRate.of(30))
      val decoded = item.clippedUs()
      clip.outputDuration shouldBe outputLengthOf(3.seconds, speed)
      (item.presentationDurationUs - length) shouldBeInRange 0L..speedStepUs(length)
      (SpeedProviderMapper(item.speedProvider).getAdjustedTimeUs(decoded) - length) shouldBeInRange
        0L..speedStepUs(length)
      item.speedParameters.shouldMaintainPitch shouldBe true
    }
  }

  @Test
  fun `an item at speed one whose samples were never read carries no speed at all`() {
    val clip = clip(source = "clip0.mp4", length = 3.seconds, at = Duration.ZERO, start = Duration.ZERO)

    val item =
      composition(listOf(clip), frameRate = FrameRate.of(30))
        .toMedia3OnDeviceRoute(Media3ClipReads.None)
        .sequences
        .first()
        .editedMediaItems
        .single()

    item.speedProvider shouldBe SpeedProvider.DEFAULT
  }

  @Test
  fun `media3's frame rate cap keeps every sample a slot shows on that slot and drops the rest`() {
    listOf(0.7, 1.0, 1.5, 3.0, CLIP_SPEED_RANGE.endInclusive).forEach { speed ->
      val start = 1.seconds / 30 / 4
      val clip = clip(source = "clip0.mp4", length = 3.seconds, at = 1.seconds, start = start, speed = speed)

      val item =
        composition(listOf(clip), frameRate = FrameRate.of(30))
          .lower()
          .first()
          .editedMediaItems
          .last()

      val opens = item.mediaItem.clippingConfiguration.startPositionUs
      val closes = item.mediaItem.clippingConfiguration.endPositionUs
      val mapper = SpeedProviderMapper(item.speedProvider)
      val decoded =
        (0 until SOURCE_LENGTH.inWholeMicroseconds * SOURCE_RATE / MICROS_PER_SECOND)
          .map { sample(it).inWholeMicroseconds }
          .filter { it in opens..<closes }
          .map { mapper.getAdjustedTimeUs(it - opens) }
      val step = MICROS_PER_SECOND / 30
      var tick = -1L
      val kept =
        decoded.filter { written ->
          val keeps = tick < 0 || written >= tick
          if (keeps) tick = if (tick < 0) written + step else tick + step
          keeps
        }

      val slots = outputSlotsOf(clip.span, FrameRate.of(30))
      val opensAt = outputSlotTime(slots.first, FrameRate.of(30))
      val expected =
        slots
          .groupBy { shownAt(clip, it, FrameRate.of(30)) }
          .map { (_, showing) -> (outputSlotTime(showing.first(), FrameRate.of(30)) - opensAt).inWholeMicroseconds }
      withClue("speed $speed") { kept shouldBe expected }
    }
  }

  @Test
  fun `a preview reads a frame at speed through the shared offset`() {
    listOf(0.7, 1.5).forEach { speed ->
      val clip = clip(source = "clip0.mp4", length = 3.seconds, at = 1.seconds, start = Duration.ZERO, speed = speed)
      val composition = composition(listOf(clip), frameRate = FrameRate.of(30), trackStart = 1.seconds)

      val span = composition.toMedia3PreviewOnDeviceRoute(boundsOf(composition)).spans.last()

      span.speed.constantFactor shouldBe speed
      val slot = outputSlotOf(1.seconds + clip.outputDuration / 2, FrameRate.of(30))
      val at = outputSlotTime(slot, FrameRate.of(30))
      val opens = span.item.clippingConfiguration.startPositionUs.microseconds
      (span.positionIn(at) - sourceLengthOf(at - span.start, speed)).absoluteValue shouldBeLessThanOrEqualTo
        1.seconds / 30 / 2
      span.positionIn(at) shouldBe shownAt(clip, slot, FrameRate.of(30)) - opens
    }
  }

  @Test
  fun `an audio item at speed carries its window and runs its own stretch`() {
    listOf(0.7, 1.5).forEach { speed ->
      val clip = clip(source = "clip0.mp4", length = 3.seconds, at = Duration.ZERO, start = 1.seconds, speed = speed)

      val item =
        composition(listOf(clip), frameRate = FrameRate.of(30))
          .lower()
          .last()
          .editedMediaItems
          .single()

      item.window() shouldBe (1.seconds.inWholeMicroseconds to 4.seconds.inWholeMicroseconds)
      item.presentationDurationUs shouldBe clip.outputDuration.inWholeMicroseconds
      item.speedProvider shouldBe SpeedProvider.DEFAULT
      item.effects.audioProcessors.count { it is SonicAudioProcessor } shouldBe 1
    }
  }

  @Test
  fun `a ramped item shows on each slot the frame its speed steps reach`() {
    val start = 500.milliseconds
    val ramp =
      ClipSpeed.Ramp(
        listOf(SpeedPoint(start, 1.0), SpeedPoint(1500.milliseconds, 0.25), SpeedPoint(2500.milliseconds, 1.0)),
      )
    val steps = speedStepsOf(ramp, start, 2500.milliseconds, FrameRate.of(30))
    val clip = clip(source = "clip0.mp4", length = 2.seconds, at = 1.seconds, start = start, steps = steps)
    val composition = composition(listOf(clip), frameRate = FrameRate.of(30), trackStart = 1.seconds)

    val item =
      composition
        .lower()
        .first()
        .editedMediaItems
        .last()
    val span = composition.toMedia3PreviewOnDeviceRoute(boundsOf(composition)).spans.last()

    (item.presentationDurationUs - slotLengthUs(clip, FrameRate.of(30))) shouldBeInRange
      0L..speedStepUs(slotLengthUs(clip, FrameRate.of(30)))
    span.speed shouldBe steps
    val opens = span.item.clippingConfiguration.startPositionUs.microseconds
    steps.steps.forEachIndexed { index, step ->
      val slot = outputSlotOf(1.seconds + (step.outputFrom + step.outputTo) / 2, FrameRate.of(30))
      val at = outputSlotTime(slot, FrameRate.of(30))
      withClue("slot $slot in step $index at factor ${step.factor}") {
        span.positionIn(at) shouldBe shownAt(clip, slot, FrameRate.of(30)) - opens
      }
    }
  }

  private companion object {
    const val SPEED_ONE_SLACK = 1e-4
  }
}
