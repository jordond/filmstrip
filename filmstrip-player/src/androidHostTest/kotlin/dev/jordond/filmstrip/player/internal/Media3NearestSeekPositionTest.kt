package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.transform.internal.SyncNeighbours
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import dev.jordond.filmstrip.transform.internal.steadySpeedSteps
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.shouldBe
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class Media3NearestSeekPositionTest {
  @Test
  fun `a source at the rate of the edit starts decode on the key`() =
    runTest { landsAtOrAfterTheKey(clipOf(rate = 30)) }

  @Test
  fun `a 24 fps source in a 30 fps edit starts decode on the key`() =
    runTest { landsAtOrAfterTheKey(clipOf(rate = 24)) }

  @Test
  fun `a 60 fps source in a 30 fps edit starts decode on the key`() =
    runTest { landsAtOrAfterTheKey(clipOf(rate = 60)) }

  @Test
  fun `a 25 fps source in a 30 fps edit starts decode on the key`() =
    runTest { landsAtOrAfterTheKey(clipOf(rate = 25)) }

  @Test
  fun `an ntsc source in an ntsc edit starts decode on the key`() =
    runTest {
      landsAtOrAfterTheKey(clipOf(rate = 24, ntsc = true, editNtsc = true))
    }

  @Test
  fun `an ntsc source in a 30 fps edit starts decode on the key`() =
    runTest {
      landsAtOrAfterTheKey(clipOf(rate = 24, ntsc = true))
    }

  @Test
  fun `a 24 fps source with keys off the millisecond grid starts decode on the key`() =
    runTest { landsAtOrAfterTheKey(clipOf(rate = 24, keyEvery = 10)) }

  @Test
  fun `a 30 fps source with keys off the millisecond grid starts decode on the key`() =
    runTest { landsAtOrAfterTheKey(clipOf(rate = 30, keyEvery = 7)) }

  @Test
  fun `a 60 fps source with keys off the millisecond grid starts decode on the key`() =
    runTest { landsAtOrAfterTheKey(clipOf(rate = 60, keyEvery = 7)) }

  @Test
  fun `a clip at double speed starts decode on the key`() =
    runTest {
      landsAtOrAfterTheKey(clipOf(rate = 30, speed = 2.0))
    }

  @Test
  fun `a 24 fps clip in slow motion starts decode on the key`() =
    runTest {
      landsAtOrAfterTheKey(clipOf(rate = 24, speed = 0.5))
    }

  @Test
  fun `a 24 fps clip trimmed off the slot grid starts decode on the key`() =
    runTest {
      landsAtOrAfterTheKey(clipOf(rate = 24, start = 20.milliseconds))
    }

  @Test
  fun `a trimmed clip starts decode on the key`() =
    runTest {
      landsAtOrAfterTheKey(clipOf(rate = 24, start = 2.seconds, end = 9.seconds))
    }

  @Test
  fun `the second clip of a sequence starts decode on the key`() =
    runTest {
      landsAtOrAfterTheKey(clipOf(rate = 24, opening = 3.seconds))
    }

  @Test
  fun `the last slot of a clip starts decode on the key`() =
    runTest {
      val key = frameTime(30, 60)
      landsAtOrAfterTheKey(clipOf(rate = 30, end = key + 20.milliseconds, keyAt = listOf(key)))
    }

  @Test
  fun `a seek after one that reached for a key keeps the reach to itself`() =
    runTest {
      val shape = clipOf(rate = 24, keyEvery = 10)
      val rig = rigOf(shape)
      val keyAt =
        shape.keys
          .map { shape.clip.span.start + shape.clip.speed.outputOffsetAt(it - shape.clip.start) }
          .first { it.inWholeNanoseconds % NANOS_PER_MS != 0L }

      rig.seeks.seek(keyAt + SLIVER, SeekAccuracy.Nearest, wrap = false) { }
      runCurrent()
      rig.nearest = { NearestSeekLanding(shape.composition.seekLandingOf(it), onKey = false) }
      rig.seeks.seek(keyAt + SLIVER, SeekAccuracy.Nearest, wrap = false) { }
      runCurrent()

      (rig.reachAtSeek.first() > 0) shouldBe true
      rig.reachAtSeek.last() shouldBe 0
    }

  @Test
  fun `an exact seek to a key slot reaches for nothing`() =
    runTest {
      val shape = clipOf(rate = 24)
      val rig = rigOf(shape)
      val key = shape.keys.first()
      val keyAt = shape.clip.span.start + shape.clip.speed.outputOffsetAt(key - shape.clip.start)

      rig.seeks.seek(keyAt + SLIVER, SeekAccuracy.Exact, wrap = false) { }
      runCurrent()

      rig.reachAtSeek.distinct() shouldBe listOf(0L)
    }

  private fun TestScope.rigOf(shape: Shape): HeldPinRig =
    HeldPinRig(
      this,
      playing = false,
      real = shape.composition,
      rate = shape.rate,
      heldFirstSlot = shape::firstSlotOf,
    ).also { rig -> rig.nearest = { shape.landingOf(it) } }

  private suspend fun Shape.landingOf(position: Duration): NearestSeekLanding =
    composition.nearestSeekLanding(position) { _, ask ->
      SyncNeighbours(
        before = keys.lastOrNull { time -> time <= ask.at && time >= ask.from },
        after = keys.firstOrNull { time -> time > ask.at && time <= ask.to },
      )
    }

  private suspend fun TestScope.landsAtOrAfterTheKey(shape: Shape) {
    shape.keys.shouldNotBeEmpty()
    for (key in shape.keys) {
      val keyAt = shape.clip.span.start + shape.clip.speed.outputOffsetAt(key - shape.clip.start)
      val rig = rigOf(shape)
      val landing = rig.nearest(keyAt + SLIVER)

      rig.seeks.seek(keyAt + SLIVER, SeekAccuracy.Nearest, wrap = false) { }
      runCurrent()

      val positions = mutableListOf<Long>()
      verify(atLeast = 1) { rig.player.seekTo(capture(positions)) }
      val position = positions.last().milliseconds
      val reach = rig.reachAtSeek.last().microseconds
      val read = minOf(shape.firstSlotOf(landing.time), keyAt)
      withClue(
        "key $key of a clip at $keyAt read at $read, landing ${landing.time}, position $position, reach $reach",
      ) {
        landing.onKey shouldBe true
        landing.keyAt shouldBe keyAt
        position shouldBe read.toMediaMs().milliseconds
        position shouldBeLessThanOrEqualTo read
        reach shouldBe (keySeekReach(position, read, landing.sourceSpan) ?: Duration.ZERO)
        shape.clip.sourceTimeAt(position) + reach shouldBeGreaterThanOrEqualTo shape.clip.sourceTimeAt(read)
        if (read > position) {
          val nudge = seekNudgeMs(position.inWholeMilliseconds).milliseconds
          shape.clip.sourceTimeAt(nudge) + reach shouldBeLessThan shape.clip.sourceTimeAt(read)
        }
        shape.nextFirstSlot(landing.time)?.let { position shouldBeLessThan it }
      }
    }
  }

  private class Shape(
    val rate: FrameRate,
    val composition: ResolvedComposition,
    val clip: ResolvedClip,
    val frames: List<Duration>,
    val keys: List<Duration>,
  ) {
    private val slots = outputSlotsOf(clip.span, rate)

    private fun frameOf(slot: Long): Int? =
      nearestSourceFrame(
        frames,
        sourceTimeOfSlot(clip.start, clip.span.start, clip.speed, slot, rate, clip.runStart),
      )

    fun firstSlotOf(position: Duration): Duration {
      var slot = outputSlotOf(position, rate)
      if (slot !in slots) return position
      while (slot > slots.first && frameOf(slot - 1) == frameOf(slot)) slot--
      return outputSlotTime(slot, rate)
    }

    fun nextFirstSlot(landing: Duration): Duration? {
      val slot = outputSlotOf(landing, rate)
      val shown = frameOf(slot)
      return (slot + 1..slots.last).firstOrNull { frameOf(it) != shown }?.let { outputSlotTime(it, rate) }
    }
  }

  private fun clipOf(
    rate: Int,
    ntsc: Boolean = false,
    editNtsc: Boolean = false,
    speed: Double = 1.0,
    start: Duration = Duration.ZERO,
    end: Duration = SOURCE_LENGTH,
    opening: Duration = Duration.ZERO,
    keyAt: List<Duration>? = null,
    keyEvery: Int? = null,
  ): Shape {
    val editRate = if (editNtsc) FrameRate.ntsc(EDIT_RATE) else FrameRate.of(EDIT_RATE)
    val sourceRate = if (ntsc) FrameRate.ntsc(rate) else FrameRate.of(rate)
    val keyed =
      nearestClip(
        start,
        end,
        opening,
        index = if (opening > Duration.ZERO) 1 else 0,
        speed = steadySpeedSteps(speed, end - start),
      )
    val before =
      if (opening > Duration.ZERO) {
        listOf(nearestClip(Duration.ZERO, opening, Duration.ZERO, index = 0))
      } else {
        emptyList()
      }
    val composition = nearestComposition(editRate, before + keyed)
    val frames =
      generateSequence(0L) { it + 1 }
        .map { frameTime(sourceRate, it) }
        .takeWhile { it <= end }
        .toList()
    val gap = keyEvery ?: (sourceRate.numerator / sourceRate.denominator.toDouble()).roundToInt()
    val keys =
      keyAt
        ?: frames.filterIndexed {
          index,
          time,
          ->
          index % gap == 0 && time > start + 1.seconds && time < end - 1.seconds
        }
    return Shape(editRate, composition, keyed, frames, keys)
  }

  private fun frameTime(
    rate: Int,
    index: Long,
  ): Duration = frameTime(FrameRate.of(rate), index)

  private fun frameTime(
    rate: FrameRate,
    index: Long,
  ): Duration = (index * MICROS_PER_SECOND * rate.denominator / rate.numerator).microseconds

  private companion object {
    const val EDIT_RATE = 30
    const val MICROS_PER_SECOND = 1_000_000L
    const val NANOS_PER_MS = 1_000_000L
    val SOURCE_LENGTH: Duration = 10.seconds
    val SLIVER: Duration = 5.milliseconds
  }
}
