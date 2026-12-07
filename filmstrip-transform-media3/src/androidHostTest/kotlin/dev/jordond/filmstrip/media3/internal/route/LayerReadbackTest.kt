package dev.jordond.filmstrip.media3.internal.route

import android.net.Uri
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.media3.internal.preview.Media3Preview
import dev.jordond.filmstrip.media3.internal.preview.toMedia3Preview
import dev.jordond.filmstrip.media3.internal.route.LanePlans.FIRST
import dev.jordond.filmstrip.media3.internal.route.LanePlans.RATE
import dev.jordond.filmstrip.media3.internal.route.LanePlans.SECOND
import dev.jordond.filmstrip.media3.internal.route.LanePlans.THIRD
import dev.jordond.filmstrip.media3.internal.route.LanePlans.clip
import dev.jordond.filmstrip.media3.internal.route.LanePlans.clips
import dev.jordond.filmstrip.media3.internal.route.LanePlans.layerTrack
import dev.jordond.filmstrip.media3.internal.route.LanePlans.planOf
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import kotlin.test.BeforeTest
import kotlin.test.Test

@OptIn(ExperimentalFilmstripApi::class)
class LayerReadbackTest {
  @BeforeTest
  fun stubUri() {
    mockkStatic(Uri::class)
    every { Uri.fromFile(any()) } returns mockk(relaxed = true)
    every { Uri.parse(any()) } returns mockk(relaxed = true)
  }

  @Test
  fun `a readback inside a layer draws the layer first and mixes it over the primary`() {
    val plan = layered(HALF)
    val preview = plan.preview()
    val settings = plan.laneCompositorSettings().shouldNotBeNull()

    val readback = preview.readbackAt(outputSlotTime(INSIDE, RATE), revision = 1).shouldNotBeNull()
    val layer = readback.mixedIn.single()

    readback.span.lane shouldBe FIRST_LANE
    layer.span.lane shouldBe settings.layers.single().sequence
    layer.effects.count { it is LaneCapture } shouldBe 1
    layer.mixedIn.shouldBeEmpty()
    readback.effects
      .filterIsInstance<LayerMix>()
      .single()
      .draw shouldBe settings.layers.drawsAt(INSIDE).single()
    readback.effects.none { it is LaneMix } shouldBe true
  }

  @Test
  fun `a readback before a layer or at zero opacity reads the primary alone`() {
    val before = layered(HALF).preview().readbackAt(outputSlotTime(BEFORE, RATE), revision = 1).shouldNotBeNull()
    val hidden = layered(0f).preview().readbackAt(outputSlotTime(INSIDE, RATE), revision = 1).shouldNotBeNull()

    listOf(before, hidden).forEach { readback ->
      readback.span.lane shouldBe FIRST_LANE
      readback.mixedIn.shouldBeEmpty()
      readback.effects.none { it is LayerMix || it is LaneCapture } shouldBe true
    }
  }

  @Test
  fun `a readback inside a transition under two layers draws the partner then each layer in paint order`() {
    val plan = planOf(clips(TransitionKind.Dissolve), layers = listOf(layerTrack(HALF), layerTrack(THIRD_OPACITY)))
    val settings = plan.laneCompositorSettings().shouldNotBeNull()
    val slot = SECOND.first + 4

    val readback = plan.preview().readbackAt(outputSlotTime(slot, RATE), revision = 1).shouldNotBeNull()

    readback.mixedIn.map { it.span.lane } shouldBe listOf(SECOND_LANE) + settings.layers.map { it.sequence }
    val mixes = readback.effects.filter { it is LaneMix || it is LayerMix }
    mixes.first().shouldBeInstanceOf<LaneMix>()
    mixes.drop(1).map { (it as LayerMix).draw.opacity } shouldBe listOf(HALF, THIRD_OPACITY)
  }

  @Test
  fun `an opacity change swaps into the standing compositor through zero and back`() {
    val preview = layered(HALF).preview()
    val standing = preview.composition.videoCompositorSettings.shouldBeInstanceOf<LaneCompositorSettings>()

    listOf(THIRD_OPACITY, 0f, HALF).forEach { opacity ->
      val next = layered(opacity)
      preview.updateParameters(next, Media3ClipReads.None) shouldBe true
      standing.layers shouldBe next.laneCompositorSettings().shouldNotBeNull().layers
      standing.layerDrawsAt(outputSlotTime(INSIDE, RATE).inWholeMicroseconds).map { it.opacity } shouldBe
        listOfNotNull(opacity.takeIf { it > 0f })
    }
  }

  @Test
  fun `a layer moved in time is not swapped`() {
    val preview = layered(HALF).preview()
    val moved = planOf(listOf(clip(FIRST.first..THIRD.last, lane = 0)), layers = listOf(layerTrack(HALF, THIRD)))

    layered(HALF)
      .laneCompositorSettings()
      .shouldNotBeNull()
      .layerSwapTo(moved.laneCompositorSettings())
      .shouldBeNull()
    preview.updateParameters(moved, Media3ClipReads.None) shouldBe false
    preview.composition.videoCompositorSettings
      .shouldBeInstanceOf<LaneCompositorSettings>()
      .layers
      .single()
      .slots shouldBe listOf(SECOND)
  }

  private fun layered(opacity: Float): ResolvedComposition =
    planOf(listOf(clip(FIRST.first..THIRD.last, lane = 0)), layers = listOf(layerTrack(opacity)))

  private fun ResolvedComposition.preview(): Media3Preview = toMedia3Preview(Media3ClipReads.None, Media3Route.TwoInput)

  private companion object {
    const val HALF = 0.5f
    const val THIRD_OPACITY = 0.3f
    val BEFORE = FIRST.first + 5
    val INSIDE = SECOND.first + 10
  }
}
