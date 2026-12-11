package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.transform.internal.KeyAsk
import dev.jordond.filmstrip.transform.internal.SpeedStep
import dev.jordond.filmstrip.transform.internal.SpeedSteps
import dev.jordond.filmstrip.transform.internal.SyncNeighbours
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedLayer
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import dev.jordond.filmstrip.transform.internal.steadySpeedSteps
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class NearestSeekLandingTest {
  private val rate = FrameRate.of(RATE)
  private val asks = mutableListOf<KeyAsk>()

  private fun reader(keys: List<Duration>): suspend (MediaSource, KeyAsk) -> SyncNeighbours? =
    { _, ask ->
      asks += ask
      SyncNeighbours(
        before = keys.lastOrNull { it <= ask.at && it >= ask.from },
        after = keys.firstOrNull { it > ask.at && it <= ask.to },
      )
    }

  private suspend fun ResolvedComposition.landingTime(
    target: Duration,
    read: suspend (MediaSource, KeyAsk) -> SyncNeighbours?,
  ): Duration = nearestSeekLanding(target, read = read).time

  private fun slotTimeOf(time: Duration): Duration = outputSlotTime(outputSlotOf(time, rate), rate)

  @Test
  fun `a target within the tolerance either side of a key lands on the key's slot`() =
    runTest {
      val composition = composition(listOf(clip(0.seconds, 10.seconds, 0.seconds)))
      val keys = (0..10).map { it.seconds }
      val landing = slotTimeOf(KEY)

      for (offset in listOf(TOLERANCE * 0.2, TOLERANCE * 0.5, TOLERANCE * 0.8)) {
        composition.landingTime(KEY + offset, reader(keys)) shouldBe landing
        composition.landingTime(KEY - offset, reader(keys)) shouldBe landing
      }
    }

  @Test
  fun `a target beyond the tolerance of every key lands exactly`() =
    runTest {
      val composition = composition(listOf(clip(0.seconds, 10.seconds, 0.seconds)))
      val keys = (0..10).map { it.seconds }

      for (offset in listOf(TOLERANCE * 1.2, TOLERANCE * 2, 500.milliseconds)) {
        composition.landingTime(KEY + offset, reader(keys)) shouldBe composition.seekLandingOf(KEY + offset)
        composition.landingTime(KEY - offset, reader(keys)) shouldBe composition.seekLandingOf(KEY - offset)
      }
    }

  @Test
  fun `a key off the slot grid lands on the first slot at or after it`() =
    runTest {
      val key = 1001.milliseconds
      val composition = composition(listOf(clip(0.seconds, 1968.milliseconds, 0.seconds)))
      val landing = composition.landingTime(1200.milliseconds, reader(listOf(Duration.ZERO, key)))
      val slot = outputSlotOf(landing, rate)
      val clip =
        composition.tracks
          .first()
          .clips
          .first()

      sourceTimeOfSlot(clip.start, clip.span.start, clip.speed, slot, rate, clip.runStart) shouldBeGreaterThanOrEqualTo
        key
      sourceTimeOfSlot(clip.start, clip.span.start, clip.speed, slot - 1, rate, clip.runStart) shouldBeLessThan key
    }

  @Test
  fun `the reach follows the clip's speed through a steady speed up`() =
    runTest {
      val fast = clip(0.seconds, 20.seconds, 0.seconds, speed = steadySpeedSteps(2.0, 20.seconds))
      val composition = composition(listOf(fast))
      val target = 5.seconds
      val exact = composition.seekLandingOf(target)

      composition.landingTime(target, reader(emptyList()))

      asks.single().from shouldBe fast.speed.sourceOffsetAt(exact - TOLERANCE)
      asks.single().to shouldBe fast.speed.sourceOffsetAt(exact + TOLERANCE)
    }

  @Test
  fun `the reach follows the clip's speed through a steady slow down`() =
    runTest {
      val slow = clip(0.seconds, 5.seconds, 0.seconds, speed = steadySpeedSteps(0.5, 5.seconds))
      val composition = composition(listOf(slow))
      val target = 5.seconds
      val exact = composition.seekLandingOf(target)

      composition.landingTime(target, reader(emptyList()))

      asks.single().from shouldBe slow.speed.sourceOffsetAt(exact - TOLERANCE)
      asks.single().to shouldBe slow.speed.sourceOffsetAt(exact + TOLERANCE)
    }

  @Test
  fun `the reach follows the second step of a ramp`() =
    runTest {
      val steps =
        SpeedSteps(
          listOf(
            SpeedStep(0.seconds, 4.seconds, 0.seconds, 4.seconds, 1.0),
            SpeedStep(4.seconds, 12.seconds, 4.seconds, 8.seconds, 2.0),
          ),
        )
      val ramp = clip(0.seconds, 12.seconds, 0.seconds, speed = steps)
      val composition = composition(listOf(ramp))
      val target = 6.seconds
      val exact = composition.seekLandingOf(target)

      composition.landingTime(target, reader(emptyList()))

      asks.single().from shouldBe steps.sourceOffsetAt(exact - TOLERANCE)
      asks.single().to shouldBe steps.sourceOffsetAt(exact + TOLERANCE)
      asks.single().from shouldBe 7500.milliseconds
    }

  @Test
  fun `a key further out in source time counts at speed two and not at speed one`() =
    runTest {
      val away = 400.milliseconds
      val fast = composition(listOf(clip(0.seconds, 20.seconds, 0.seconds, speed = steadySpeedSteps(2.0, 20.seconds))))
      val steady = composition(listOf(clip(0.seconds, 10.seconds, 0.seconds)))
      val target = 5.seconds

      val fastKey =
        fast.tracks
          .first()
          .clips
          .first()
          .sourceTimeAt(fast.seekLandingOf(target)) + away
      val steadyKey = steady.seekLandingOf(target) + away

      fast.landingTime(target, reader(listOf(fastKey))) shouldBe slotTimeOf(fastKey / 2)
      steady.landingTime(target, reader(listOf(steadyKey))) shouldBe steady.seekLandingOf(target)
    }

  @Test
  fun `a tie between two keys takes the earlier`() =
    runTest {
      val composition = composition(listOf(clip(0.seconds, 10.seconds, 0.seconds)))
      val target = 2.seconds
      val gap = 200.milliseconds
      val early = target - gap

      composition.landingTime(target, reader(listOf(early, target + gap))) shouldBe slotTimeOf(early)
    }

  @Test
  fun `a clip with a span offset and a trim keeps the reach inside its trim`() =
    runTest {
      val first = clip(0.seconds, 5.seconds, 0.seconds)
      val second = clip(20100.milliseconds, 25.seconds, 5.seconds, index = 1)
      val composition = composition(listOf(first, second))
      val keys = listOf(20.seconds, 20400.milliseconds)

      composition.landingTime(5.seconds, reader(keys)) shouldBe composition.seekLandingOf(5.seconds)
      asks.single().from shouldBe second.start

      asks.clear()
      val landing = composition.landingTime(5450.milliseconds, reader(keys))
      landing shouldBe slotTimeOf(5300.milliseconds)
      sourceTimeOfSlot(
        second.start,
        second.span.start,
        second.speed,
        outputSlotOf(landing, rate),
        rate,
        second.runStart,
      ) shouldBe
        20400.milliseconds
    }

  @Test
  fun `a slot in the held tail lands exactly and reads nothing`() =
    runTest {
      val composition = composition(listOf(clip(0.seconds, 5.seconds, 0.seconds)), duration = 8.seconds)

      composition.landingTime(7.seconds, reader(listOf(7.seconds))) shouldBe composition.seekLandingOf(7.seconds)
      asks.shouldBeEmpty()
    }

  @Test
  fun `a looping primary lands exactly and reads nothing`() =
    runTest {
      val composition = composition(listOf(clip(0.seconds, 10.seconds, 0.seconds)), looping = true)

      composition.landingTime(KEY + TOLERANCE / 2, reader(listOf(KEY))) shouldBe
        composition.seekLandingOf(KEY + TOLERANCE / 2)
      asks.shouldBeEmpty()
    }

  @Test
  fun `a slot inside a transition lands exactly and reads nothing`() =
    runTest {
      val window = TimeRange.of(KEY - 500.milliseconds, KEY + 500.milliseconds)
      val mix =
        ResolvedTransition(
          TransitionKind.Dissolve,
          window,
          outputSlotsOf(window, rate),
          Easing.Linear,
          TransitionPartner.Colour(ArgbColor.Black),
        )
      val composition = composition(listOf(clip(0.seconds, 10.seconds, 0.seconds, transitionIn = mix)))

      composition.landingTime(KEY + TOLERANCE / 2, reader(listOf(KEY))) shouldBe
        composition.seekLandingOf(KEY + TOLERANCE / 2)
      asks.shouldBeEmpty()
    }

  @Test
  fun `a solid and a still land exactly and read nothing`() =
    runTest {
      val solid = MediaSource.Solid(ArgbColor.Black, 10.seconds)
      val still = MediaSource.Image(ImageSource.ofPath("still.png"), 10.seconds)

      for (source in listOf(solid, still)) {
        val composition = composition(listOf(clip(0.seconds, 10.seconds, 0.seconds, source = source)))
        composition.landingTime(KEY + TOLERANCE / 2, reader(listOf(KEY))) shouldBe
          composition.seekLandingOf(KEY + TOLERANCE / 2)
      }
      asks.shouldBeEmpty()
    }

  @Test
  fun `an unreadable source lands exactly`() =
    runTest {
      val composition = composition(listOf(clip(0.seconds, 10.seconds, 0.seconds)))

      composition.landingTime(KEY + TOLERANCE / 2) { _, _ -> null } shouldBe
        composition.seekLandingOf(KEY + TOLERANCE / 2)
    }

  @Test
  fun `a target inside a key's own off grid slot lands on that slot and reports a key`() =
    runTest {
      val composition = composition(listOf(clip(0.seconds, 10.seconds, 0.seconds)))
      val key = outputSlotTime(31, rate)
      val landing = composition.nearestSeekLanding(key + 5.milliseconds, read = reader(listOf(Duration.ZERO, key)))

      key.inWholeNanoseconds % 1_000_000L shouldNotBe 0L
      landing.time shouldBe key
      landing.onKey shouldBe true
    }

  @Test
  fun `a target beyond every key reports no key`() =
    runTest {
      val composition = composition(listOf(clip(0.seconds, 10.seconds, 0.seconds)))
      val landing = composition.nearestSeekLanding(KEY + 500.milliseconds, read = reader((0..10).map { it.seconds }))

      landing.time shouldBe composition.seekLandingOf(KEY + 500.milliseconds)
      landing.onKey shouldBe false
    }

  @Test
  fun `a slot no primary clip covers lands exactly and reads nothing`() =
    runTest {
      val first = clip(0.seconds, 5.seconds, 0.seconds)
      val second = clip(20.seconds, 25.seconds, 7.seconds, index = 1)
      val composition = composition(listOf(first, second))

      for (target in listOf(6.seconds, 5500.milliseconds)) {
        val landing = composition.nearestSeekLanding(target, read = reader(listOf(5.seconds, 7.seconds)))
        landing.time shouldBe composition.seekLandingOf(target)
        landing.onKey shouldBe false
      }
      asks.shouldBeEmpty()
    }

  @Test
  fun `a slot before the first primary clip lands exactly and reads nothing`() =
    runTest {
      val composition = composition(listOf(clip(0.seconds, 5.seconds, 2.seconds)))

      for (target in listOf(500.milliseconds, 1.seconds, 1900.milliseconds)) {
        val landing = composition.nearestSeekLanding(target, read = reader(listOf(Duration.ZERO)))
        landing.time shouldBe composition.seekLandingOf(target)
        landing.onKey shouldBe false
      }
      asks.shouldBeEmpty()
    }

  @Test
  fun `a key of a slower source in a faster edit lands on its first slot when the slot before repeats it`() =
    runTest {
      val composition = composition(listOf(clip(0.seconds, 5.seconds, 0.seconds)))
      val clip =
        composition.tracks
          .first()
          .clips
          .first()
      val frames = (0 until SOURCE_FRAMES).map { (it * MICROS_A_SECOND / SOURCE_RATE).microseconds }
      val keys = frames.filterIndexed { index, _ -> index % KEY_EVERY == 0 }

      fun timeOf(slot: Long) = sourceTimeOfSlot(clip.start, clip.span.start, clip.speed, slot, rate, clip.runStart)

      fun firstSlotOf(key: Duration) = (0L..MAX_SLOT).first { timeOf(it) >= key }
      val repeated =
        keys.drop(1).filter { key ->
          val slot = firstSlotOf(key)
          nearestSourceFrame(frames, timeOf(slot - 1)) == nearestSourceFrame(frames, timeOf(slot))
        }

      repeated.shouldNotBeEmpty()
      for (key in repeated) {
        val landing = composition.nearestSeekLanding(key + 5.milliseconds, read = reader(keys))
        landing.time shouldBe outputSlotTime(firstSlotOf(key), rate)
        landing.onKey shouldBe true
      }
    }

  @Test
  fun `a key of a slower source in a trimmed faster edit carries its own off grid time`() =
    runTest {
      val composition = composition(listOf(clip(1.seconds, 10.seconds, 3.seconds)))
      val key = (SOURCE_KEY_FRAME * MICROS_A_SECOND / SOURCE_RATE).microseconds
      val stamped = 3.seconds + (key - 1.seconds)

      val landing = composition.nearestSeekLanding(stamped + 5.milliseconds, read = reader(listOf(1.seconds, key)))

      landing.onKey shouldBe true
      landing.keyAt shouldBe stamped
      (stamped.inWholeNanoseconds % 1_000_000L) shouldNotBe 0L
      landing.keyAt shouldBeLessThanOrEqualTo landing.time
      (landing.time - landing.keyAt) shouldBeLessThan (MICROS_A_SECOND / RATE).microseconds
    }

  @Test
  fun `a landing on a key of a slowed clip spans the source the clip plays`() =
    runTest {
      val slow = clip(1.seconds, 6.seconds, 3.seconds, speed = steadySpeedSteps(0.5, 5.seconds))
      val composition = composition(listOf(slow))
      val key = 2.seconds
      val stamped = slow.span.start + slow.speed.outputOffsetAt(key - slow.start)

      val landing = composition.nearestSeekLanding(stamped, read = reader(listOf(1.seconds, key)))

      landing.onKey shouldBe true
      landing.sourceSpan(stamped - 3.milliseconds, stamped) shouldBe 1500.microseconds
      landing.sourceSpan(stamped - 3.milliseconds, stamped) shouldBe
        slow.sourceTimeAt(stamped) - slow.sourceTimeAt(stamped - 3.milliseconds)
    }

  @Test
  fun `a landing off a key spans the time between two times`() =
    runTest {
      val composition = composition(listOf(clip(0.seconds, 10.seconds, 0.seconds)))
      val landing = composition.nearestSeekLanding(KEY + 500.milliseconds, read = reader((0..10).map { it.seconds }))

      landing.sourceSpan(1.seconds, 1.seconds + 3.milliseconds) shouldBe 3.milliseconds
    }

  @Test
  fun `a landing off a key carries the landing as its key time`() =
    runTest {
      val composition = composition(listOf(clip(0.seconds, 10.seconds, 0.seconds)))
      val landing = composition.nearestSeekLanding(KEY + 500.milliseconds, read = reader((0..10).map { it.seconds }))

      landing.keyAt shouldBe landing.time
    }

  @Test
  fun `a read that outlasts the deadline lands exactly and one inside it snaps`() =
    runTest {
      val composition = composition(listOf(clip(0.seconds, 10.seconds, 0.seconds)))
      val target = KEY + TOLERANCE / 2
      val slow = NEAREST_KEY_READ_DEADLINE + 1.milliseconds
      val quick = NEAREST_KEY_READ_DEADLINE - 1.milliseconds

      val late =
        composition.nearestSeekLanding(target) { source, ask ->
          delay(slow)
          reader(listOf(KEY))(source, ask)
        }
      late.time shouldBe composition.seekLandingOf(target)
      late.onKey shouldBe false
      testScheduler.currentTime shouldBe NEAREST_KEY_READ_DEADLINE.inWholeMilliseconds

      val inTime =
        composition.nearestSeekLanding(target) { source, ask ->
          delay(quick)
          reader(listOf(KEY))(source, ask)
        }
      inTime.time shouldBe slotTimeOf(KEY)
      inTime.onKey shouldBe true
    }

  @Test
  fun `a target with a single read asks once with the slot's source time`() =
    runTest {
      val composition = composition(listOf(clip(0.seconds, 10.seconds, 0.seconds)))
      val exact = composition.seekLandingOf(1200.milliseconds)

      composition.landingTime(1200.milliseconds, reader(listOf(KEY)))

      asks shouldHaveSize 1
      asks.single().at shouldBe exact
    }

  @Test
  fun `a layer track leaves the landing on the primary's own key and is never read`() =
    runTest {
      val primary = listOf(clip(0.seconds, 10.seconds, 0.seconds))
      val layerSource = MediaSource.Path("layer.mp4")
      val layer =
        ResolvedTrack(
          content = TrackContent.Video,
          looping = false,
          start = Duration.ZERO,
          clips = listOf(clip(0.seconds, 10.seconds, 0.seconds, index = 1, source = layerSource)),
          layer = ResolvedLayer(NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f), 1f),
        )
      val primaryKeys = listOf(KEY)
      val layerKeys = listOf(KEY + TOLERANCE * 0.3)
      val read: suspend (MediaSource, KeyAsk) -> SyncNeighbours? = { source, ask ->
        reader(if (source == layerSource) layerKeys else primaryKeys)(source, ask)
      }
      val target = KEY + TOLERANCE * 0.5

      val alone = composition(primary).landingTime(target, read)
      val sources = mutableListOf<MediaSource>()
      val layered =
        nearestComposition(rate, primary, layers = listOf(layer)).landingTime(target) { source, ask ->
          sources += source
          read(source, ask)
        }

      layered shouldBe alone
      layered shouldBe slotTimeOf(KEY)
      sources.distinct() shouldBe listOf(MediaSource.Path("clip.mp4"))
    }

  @Test
  fun `the warm read reaches either side of the playhead inside its clip`() {
    val composition = composition(listOf(clip(0.seconds, 60.seconds, 0.seconds)))

    val middle = composition.keyWarmAsk(30.seconds, 15.seconds).shouldNotBeNull().ask
    middle.at shouldBe 30.seconds
    middle.from shouldBe 15.seconds
    middle.to shouldBe 45.seconds

    val edge = composition.keyWarmAsk(5.seconds, 15.seconds).shouldNotBeNull().ask
    edge.from shouldBe Duration.ZERO
    edge.to shouldBe 20.seconds
  }

  @Test
  fun `the warm read follows the clip under the playhead and its source time`() {
    val first = clip(0.seconds, 10.seconds, 0.seconds, source = MediaSource.Path("a.mp4"))
    val second = clip(100.seconds, 130.seconds, 10.seconds, index = 1, source = MediaSource.Path("b.mp4"))
    val composition = composition(listOf(first, second))

    val ask = composition.keyWarmAsk(20.seconds, 5.seconds).shouldNotBeNull()

    ask.source shouldBe MediaSource.Path("b.mp4")
    ask.ask.at shouldBe 110.seconds
    ask.ask.from shouldBe 105.seconds
    ask.ask.to shouldBe 115.seconds
  }

  @Test
  fun `a looping primary has nothing to warm`() {
    composition(listOf(clip(0.seconds, 10.seconds, 0.seconds)), looping = true)
      .keyWarmAsk(1.seconds, 15.seconds) shouldBe null
  }

  private fun clip(
    start: Duration,
    end: Duration,
    spanStart: Duration,
    index: Int = 0,
    speed: SpeedSteps = steadySpeedSteps(1.0, end - start),
    source: MediaSource = MediaSource.Path("clip.mp4"),
    transitionIn: ResolvedTransition? = null,
  ): ResolvedClip = nearestClip(start, end, spanStart, index, speed, source, transitionIn)

  private fun composition(
    clips: List<ResolvedClip>,
    duration: Duration = clips.last().span.endExclusive!!,
    looping: Boolean = false,
  ): ResolvedComposition = nearestComposition(rate, clips, duration, looping)

  private companion object {
    const val RATE = 30
    const val SOURCE_RATE = 24L
    const val SOURCE_FRAMES = 120
    const val SOURCE_KEY_FRAME = 125L
    const val KEY_EVERY = 5
    const val MAX_SLOT = 150L
    const val MICROS_A_SECOND = 1_000_000L
    val KEY: Duration = 3.seconds
    val TOLERANCE: Duration = NEAREST_SEEK_TOLERANCE
  }
}
