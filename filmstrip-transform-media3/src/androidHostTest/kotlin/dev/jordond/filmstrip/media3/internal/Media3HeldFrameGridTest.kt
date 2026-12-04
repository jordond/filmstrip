package dev.jordond.filmstrip.media3.internal

import androidx.media3.common.util.SpeedProviderUtil
import androidx.media3.common.util.SpeedProviderUtil.SpeedProviderMapper
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.internal.preview.toMedia3Preview
import io.kotest.matchers.longs.shouldBeInRange
import io.kotest.matchers.shouldBe
import io.mockk.runs
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class Media3HeldFrameGridTest : Media3FrameGridCase() {
  @Test
  fun `an item whose slots reach past its source holds its last frame until they are filled`() {
    val clip = clip(source = "clip0.mp4", length = 2_020.milliseconds, at = Duration.ZERO, start = Duration.ZERO)

    val item =
      composition(listOf(clip), frameRate = FrameRate.of(30))
        .lower(clip to sourceEndingAt(2.seconds))
        .first()
        .editedMediaItems
        .single()

    val slots = outputSlotsOf(clip.span, FrameRate.of(30))
    val length =
      (
        outputSlotTime(
          slots.last + 1,
          FrameRate.of(30),
        ) - outputSlotTime(slots.first, FrameRate.of(30))
      ).inWholeMicroseconds
    val decoded = item.clippedUs()
    item.presentationDurationUs shouldBe length
    SpeedProviderUtil.getDurationAfterSpeedProviderApplied(item.speedProvider, decoded) shouldBe length
    SpeedProviderMapper(item.speedProvider).getAdjustedTimeUs(decoded) shouldBe length
  }

  @Test
  fun `a frame held for seconds runs for exactly the length asked`() {
    val from = sample(SOURCE_RATE - 1).inWholeMicroseconds
    val decoded = sample(SOURCE_RATE).inWholeMicroseconds

    listOf(1.seconds, 2_500.milliseconds, 4.seconds).forEach { held ->
      val length = from + held.inWholeMicroseconds
      val hold = holdingLast(from, decoded, length)

      SpeedProviderUtil.getDurationAfterSpeedProviderApplied(hold, decoded) shouldBe length
      SpeedProviderMapper(hold).getAdjustedTimeUs(decoded) shouldBe length
    }
  }

  @Test
  fun `a frame held past what a float speed can land runs at most one speed step long`() {
    val from = sample(SOURCE_RATE - 1).inWholeMicroseconds
    val decoded = sample(SOURCE_RATE).inWholeMicroseconds

    val misses =
      listOf(30.seconds, 3.minutes, 1.hours).map { held ->
        val length = from + held.inWholeMicroseconds
        val hold = holdingLast(from, decoded, length)
        val readings =
          listOf(
            SpeedProviderUtil.getDurationAfterSpeedProviderApplied(hold, decoded),
            SpeedProviderMapper(hold).getAdjustedTimeUs(decoded),
          )

        readings.forEach { (it - length) shouldBeInRange 0L..speedStepUs(length - from) }
        readings.maxOf { it - length }
      }
    misses.any { it > 0 } shouldBe true
  }

  @Test
  fun `a pace refuses a stretch that decodes nothing or has no time to run`() {
    val from = sample(SOURCE_RATE - 1).inWholeMicroseconds
    val decoded = sample(SOURCE_RATE).inWholeMicroseconds

    assertFailsWith<IllegalArgumentException> { holdingLast(fromUs = from, decodedUs = from, lengthUs = decoded) }
    assertFailsWith<IllegalArgumentException> { holdingLast(fromUs = from, decodedUs = decoded, lengthUs = from) }
  }

  @Test
  fun `a held item keeps every frame on its own time`() {
    val clip = clip(source = "clip0.mp4", length = 2_020.milliseconds, at = Duration.ZERO, start = Duration.ZERO)

    val item =
      composition(listOf(clip), frameRate = FrameRate.of(30))
        .lower(clip to sourceEndingAt(2.seconds))
        .first()
        .editedMediaItems
        .single()

    val mapper = SpeedProviderMapper(item.speedProvider)
    mapper.getAdjustedTimeUs(1.seconds.inWholeMicroseconds) shouldBe 1.seconds.inWholeMicroseconds
    mapper.getAdjustedTimeUs(sampleBefore(2.seconds).inWholeMicroseconds) shouldBe
      sampleBefore(2.seconds).inWholeMicroseconds
  }

  @Test
  fun `a preview reads a held stretch at the frame it holds`() {
    val clip = clip(source = "clip0.mp4", length = 2_020.milliseconds, at = Duration.ZERO, start = Duration.ZERO)
    val composition = composition(listOf(clip), frameRate = FrameRate.of(30))

    val span = composition.toMedia3Preview(boundsOf(composition, clip to sourceEndingAt(2.seconds))).spans.single()

    span.positionIn(2_010.milliseconds) shouldBe sampleBefore(2.seconds)
    span.positionIn(1.seconds) shouldBe 1.seconds
  }

  private fun holdingLast(
    fromUs: Long,
    decodedUs: Long,
    lengthUs: Long,
  ): SlotPace =
    SlotPace(
      ShownFrames(
        opens = Duration.ZERO,
        closes = decodedUs.microseconds,
        inputsUs = listOf(0L, fromUs),
        outputsUs = listOf(0L, fromUs),
        lengthUs = lengthUs,
        shown = listOf(0L to 0L, fromUs to fromUs),
      ),
      steps = UNIT_SPEED_STEPS,
    )
}
