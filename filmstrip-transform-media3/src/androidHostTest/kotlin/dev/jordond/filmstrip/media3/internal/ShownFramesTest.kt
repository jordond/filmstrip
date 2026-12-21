package dev.jordond.filmstrip.media3.internal

import androidx.media3.common.util.SpeedProviderUtil.SpeedProviderMapper
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.VideoTrackInfo
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.media3.internal.bounds.FrameBounds
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import dev.jordond.filmstrip.transform.internal.steadySpeedSteps
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class ShownFramesTest {
  @Test
  fun `media3's frame rate cap keeps every shown sample on its slot until the slots run a slot ahead of its ticks`() {
    listOf(30 to 55.minutes, 60 to 6.minutes).forEach { (rate, past) ->
      val step = MICROS_PER_SECOND / rate
      val onset =
        (0L..Long.MAX_VALUE).first { slot ->
          outputSlotTime(slot, FrameRate.of(rate)).inWholeMicroseconds - slot * step + SKIPPED >= step
        }
      val clip = clipOf(FrameRate.of(rate), outputSlotTime(onset + RUN_PAST, FrameRate.of(rate)) * SPEED)
      val samples = (0L until (onset + RUN_PAST + 2) * SKIP_EVERY).map { (it * MICROS_PER_SECOND / rate).microseconds }
      val bounds = FrameBounds(samples, samples.last() + (MICROS_PER_SECOND / rate).microseconds)
      val frames = checkNotNull(ShownFrames.of(clip, bounds, FrameRate.of(rate)))
      val mapper = SpeedProviderMapper(SlotPace(frames, steadySpeedSteps(SPEED, 10.seconds)))

      val decoded =
        samples
          .filter { it in frames.opens..<frames.closes }
          .map { mapper.getAdjustedTimeUs((it - frames.opens).inWholeMicroseconds) }
      var tick = -1L
      val kept =
        decoded.filter { written ->
          val keeps = tick < 0 || written >= tick
          if (keeps) tick = if (tick < 0) written + step else tick + step
          keeps
        }
      val expected =
        outputSlotsOf(clip.span, FrameRate.of(rate)).map {
          outputSlotTime(it, FrameRate.of(rate)).inWholeMicroseconds
        }

      withClue("at $rate fps") {
        outputSlotTime(onset, FrameRate.of(rate)) shouldBeGreaterThan past
        kept.take(onset.toInt() + 1) shouldBe expected.take(onset.toInt() + 1)
        kept[onset.toInt() + 1] shouldNotBe expected[onset.toInt() + 1]
      }
    }
  }

  @Test
  fun `a source slower than the output repeats each sample on the slots after the one it is written on`() {
    assertRepeatsFillEverySlot(sourceRate = 24, rate = FrameRate.of(30), speed = 1.0)
  }

  @Test
  fun `a source slower than an off grid output repeats on the slots its samples fall short of`() {
    assertRepeatsFillEverySlot(sourceRate = 24, rate = FrameRate.of(25), speed = 1.0)
  }

  @Test
  fun `a clip slowed to half repeats each sample on every slot it holds`() {
    assertRepeatsFillEverySlot(sourceRate = 30, rate = FrameRate.of(30), speed = 0.5)
  }

  @Test
  fun `a clip slowed inside the range repeats each sample on every slot it holds`() {
    assertRepeatsFillEverySlot(sourceRate = 30, rate = FrameRate.of(25), speed = 0.7)
  }

  @Test
  fun `a held tail repeats the last shown sample on every held slot and runs to its end`() {
    val rate = FrameRate.of(30)
    val (plain, clip, samples) = framesOf(sourceRate = 30, rate = rate, speed = 1.0)
    val slots = outputSlotsOf(clip.span, rate)
    val held = (slots.last + 1)..(slots.last + HELD_SLOTS)
    val bounds = FrameBounds(samples, samples.last() + (MICROS_PER_SECOND / 30).microseconds)
    val origin = outputSlotTime(slots.first, rate)

    fun into(slot: Long) = (outputSlotTime(slot, rate) - origin).inWholeMicroseconds
    val frames = checkNotNull(ShownFrames.of(clip, bounds, rate, held))

    frames.shown shouldBe plain.shown
    frames.repeatsUs shouldBe mapOf(plain.shown.last().first to held.map(::into))
    frames.lengthUs shouldBe into(held.last + 1)
  }

  @Test
  fun `a clip that skips no sample lays its stretches on the frames it shows`() {
    val frames = framesOf(sourceRate = 30, rate = FrameRate.of(30), speed = 1.0).first
    val led = frames.leading(LEAD_US)

    frames.inputsUs.packed() shouldBeSameInstanceAs frames.positionsUs.packed()
    frames.outputsUs.packed() shouldBeSameInstanceAs frames.writtenUs.packed()
    led.outputsUs.packed() shouldBeSameInstanceAs led.writtenUs.packed()
    led.writtenUs shouldBe frames.writtenUs.map { if (it == 0L) it else it + LEAD_US }
    led.inputsUs shouldBe frames.positionsUs
  }

  @Test
  fun `a clip that skips samples lays a stretch on each one it skips`() {
    val frames = framesOf(sourceRate = 30, rate = FrameRate.of(30), speed = 2.0).first

    frames.inputsUs.size shouldBeGreaterThan frames.shown.size
    frames.inputsUs.packed() shouldNotBeSameInstanceAs frames.positionsUs.packed()
    frames.shown.map { it.second } shouldBe frames.positionsUs
  }

  @Test
  fun `a clip that shows each sample once repeats none`() {
    val frames = framesOf(sourceRate = 30, rate = FrameRate.of(30), speed = 1.0).first

    frames.repeatsUs shouldBe emptyMap()
  }

  private fun assertRepeatsFillEverySlot(
    sourceRate: Int,
    rate: FrameRate,
    speed: Double,
  ) {
    val (frames, clip, samples) = framesOf(sourceRate, rate, speed)
    val slots = outputSlotsOf(clip.span, rate)
    val origin = outputSlotTime(slots.first, rate)
    val shownAt =
      slots.associate { slot ->
        val time = sourceTimeOfSlot(clip.start, clip.span.start, clip.speed, slot, rate, clip.runStart)
        (outputSlotTime(slot, rate) - origin).inWholeMicroseconds to checkNotNull(nearestSourceFrame(samples, time))
      }

    val written = frames.shown.map { (writtenUs, _) -> writtenUs }
    val repeats = frames.repeatsUs.values.flatten()
    withClue("$sourceRate fps source on a $rate fps grid at $speed") {
      (written + repeats).sorted() shouldBe shownAt.keys.sorted()
      frames.repeatsUs.forEach { (writtenUs, later) ->
        later.forEach { shownAt.getValue(it) shouldBe shownAt.getValue(writtenUs) }
        later.forEach { it shouldBeGreaterThan writtenUs }
      }
      repeats.shouldNotBeEmpty()
    }
  }

  private fun framesOf(
    sourceRate: Int,
    rate: FrameRate,
    speed: Double,
  ): Triple<ShownFrames, ResolvedClip, List<Duration>> {
    val length = 1.seconds
    val clip = clipOf(FrameRate.of(sourceRate), length, speed)
    val samples = (0L..sourceRate * 2L).map { (it * MICROS_PER_SECOND / sourceRate).microseconds }
    val bounds = FrameBounds(samples, samples.last() + (MICROS_PER_SECOND / sourceRate).microseconds)
    return Triple(checkNotNull(ShownFrames.of(clip, bounds, rate)), clip, samples)
  }

  private fun clipOf(
    rate: FrameRate,
    length: Duration,
    speed: Double = SPEED,
  ): ResolvedClip =
    ResolvedClip(
      source = MediaSource.ofPath("clip.mp4"),
      info =
        MediaInfo(
          duration = length + 1.seconds,
          video =
            VideoTrackInfo(
              codedSize = FRAME,
              displaySize = FRAME,
              rotationDegrees = 0,
              pixelAspectRatio = 1f,
              frameRate = rate,
              codec = trackCodecOf("avc1"),
              bitDepth = 8,
              colorSpace = ColorSpace.Bt709,
              hdrTransfer = null,
              bitrate = null,
              hasAlpha = false,
            ),
          audioTracks = emptyList(),
          isExportable = true,
        ),
      start = Duration.ZERO,
      end = length,
      effects = emptyList(),
      gain = ResolvedGain.constant(1f, Duration.ZERO, outputLengthOf(length, speed)),
      startsAtKeyFrame = false,
      span = TimeRange.of(Duration.ZERO, outputLengthOf(length, speed)),
      sourceIndex = 0,
      lane = 0,
      speed = steadySpeedSteps(speed, length),
    )

  private companion object {
    const val HELD_SLOTS = 12L
    const val LEAD_US = 500L
    const val SPEED = 2.0
    const val SKIP_EVERY = 2L
    const val SKIPPED = 1L
    const val RUN_PAST = 50L
    const val MICROS_PER_SECOND = 1_000_000L
    val FRAME = Size(320, 180)
  }
}
