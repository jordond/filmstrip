package dev.jordond.filmstrip.media3.internal.route

import android.net.Uri
import androidx.media3.transformer.Composition
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.media3.internal.LANE_SKIP_AFTER_US
import dev.jordond.filmstrip.media3.internal.PictureSlots
import dev.jordond.filmstrip.media3.internal.ShownFrames
import dev.jordond.filmstrip.media3.internal.SlotHold
import dev.jordond.filmstrip.media3.internal.SlotRepeat
import dev.jordond.filmstrip.media3.internal.UnwrappedEffects
import dev.jordond.filmstrip.media3.internal.readsOf
import dev.jordond.filmstrip.media3.internal.route.LanePlans.RATE
import dev.jordond.filmstrip.media3.internal.route.LanePlans.clips
import dev.jordond.filmstrip.media3.internal.route.LanePlans.lowered
import dev.jordond.filmstrip.media3.internal.route.LanePlans.planOf
import dev.jordond.filmstrip.media3.internal.samplesAt
import dev.jordond.filmstrip.media3.internal.toMedia3
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test

@OptIn(ExperimentalFilmstripApi::class)
class LaneSlotHoldTest {
  private val clips = clips(TransitionKind.Dissolve)
  private val bounds = samplesAt(sourceRate = 24, seconds = 4)
  private val reads = readsOf(clips, bounds)

  @BeforeTest
  fun stubUri() {
    mockkStatic(Uri::class)
    every { Uri.fromFile(any()) } returns mockk(relaxed = true)
    every { Uri.parse(any()) } returns mockk(relaxed = true)
  }

  @AfterTest
  fun releaseUri() {
    unmockkAll()
  }

  @Test
  fun `an export on two lanes ticks at the output rate`() {
    val parameters = planOf(clips).lowered(reads).videoFrameAggregationParameters
    val rate = parameters.frameRate.shouldNotBeNull()

    rate.numerator.toLong() * RATE.denominator shouldBe RATE.numerator.toLong() * rate.denominator
  }

  @Test
  fun `an export on two lanes lays no effect that writes more or fewer frames than it reads`() {
    val effects = planOf(clips).lowered(reads).videoItems().flatMap { it.effects.videoEffects }

    effects.filterIsInstance<SlotRepeat>().shouldBeEmpty()
    effects.filterIsInstance<PictureSlots>().shouldBeEmpty()
  }

  @Test
  fun `an export on two lanes holds a slower source's frames on the slots after the one each is written on`() {
    val composition = planOf(clips).lowered(reads)
    val holds = composition.videoItems().flatMap { it.effects.videoEffects }.filterIsInstance<SlotHold>()
    holds.shouldNotBeEmpty()

    val first = clips.first()
    val shown = checkNotNull(ShownFrames.of(first, bounds, RATE, skipAfterUs = LANE_SKIP_AFTER_US))
    holds.first().firstsUs.first() shouldBe shown.shown.first().first
  }

  @Test
  fun `a one picture export on the frame processor pipeline holds slots on the virtual clock`() {
    val one = clips.take(1)
    val composition =
      planOf(one).toMedia3(
        UnwrappedEffects,
        readsOf(one, bounds),
        ownsAudioSpeed = true,
        exactLengths = true,
        writesEverySlot = true,
        route = Media3Route.TwoInput,
        sdkInt = MEDIA3_TWO_LANE_MIN_SDK,
      )

    composition.videoFrameAggregationParameters.frameRate.shouldNotBeNull()
    val effects = composition.videoItems().flatMap { it.effects.videoEffects }
    effects.filterIsInstance<SlotRepeat>().shouldBeEmpty()
    effects.filterIsInstance<SlotHold>().shouldNotBeEmpty()
  }

  @Test
  fun `a single input export keeps repeating held frames`() {
    val composition =
      planOf(clips.take(1)).toMedia3(
        UnwrappedEffects,
        readsOf(clips.take(1), bounds),
        ownsAudioSpeed = true,
        exactLengths = true,
        writesEverySlot = true,
        route = Media3Route.Single,
      )

    composition.videoFrameAggregationParameters.frameRate.shouldBeNull()
    composition
      .videoItems()
      .flatMap { it.effects.videoEffects }
      .filterIsInstance<SlotHold>()
      .shouldBeEmpty()
  }

  @Test
  fun `a one picture export below the two lane level keeps repeating held frames off the virtual clock`() {
    val one = clips.take(1)
    val composition =
      planOf(one).toMedia3(
        UnwrappedEffects,
        readsOf(one, bounds),
        ownsAudioSpeed = true,
        exactLengths = true,
        writesEverySlot = true,
        route = Media3Route.TwoInput,
        sdkInt = MEDIA3_TWO_LANE_MIN_SDK - 1,
      )

    composition.videoFrameAggregationParameters.frameRate.shouldBeNull()
    val effects = composition.videoItems().flatMap { it.effects.videoEffects }
    effects.filterIsInstance<SlotHold>().shouldBeEmpty()
    effects.filterIsInstance<SlotRepeat>().shouldNotBeEmpty()
  }

  private fun Composition.videoItems() = sequences.flatMap { it.editedMediaItems }.filterNot { it.removeVideo }
}
