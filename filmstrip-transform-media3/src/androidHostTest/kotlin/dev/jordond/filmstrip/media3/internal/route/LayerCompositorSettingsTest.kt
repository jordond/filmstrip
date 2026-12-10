package dev.jordond.filmstrip.media3.internal.route

import android.net.Uri
import androidx.media3.common.C
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media3.internal.LANE_LEAD_US
import dev.jordond.filmstrip.media3.internal.SlotHold
import dev.jordond.filmstrip.media3.internal.SlotRepeat
import dev.jordond.filmstrip.media3.internal.bounds.ClipWindow
import dev.jordond.filmstrip.media3.internal.bounds.FrameBounds
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.media3.internal.compositionVideoEffects
import dev.jordond.filmstrip.media3.internal.fill.FillFlatten
import dev.jordond.filmstrip.media3.internal.isGap
import dev.jordond.filmstrip.media3.internal.route.LanePlans.FIRST
import dev.jordond.filmstrip.media3.internal.route.LanePlans.FRAME
import dev.jordond.filmstrip.media3.internal.route.LanePlans.HEIGHT
import dev.jordond.filmstrip.media3.internal.route.LanePlans.RATE
import dev.jordond.filmstrip.media3.internal.route.LanePlans.SECOND
import dev.jordond.filmstrip.media3.internal.route.LanePlans.THIRD
import dev.jordond.filmstrip.media3.internal.route.LanePlans.WIDTH
import dev.jordond.filmstrip.media3.internal.route.LanePlans.audioTrack
import dev.jordond.filmstrip.media3.internal.route.LanePlans.clip
import dev.jordond.filmstrip.media3.internal.route.LanePlans.clips
import dev.jordond.filmstrip.media3.internal.route.LanePlans.edge
import dev.jordond.filmstrip.media3.internal.route.LanePlans.layerTrack
import dev.jordond.filmstrip.media3.internal.route.LanePlans.lowered
import dev.jordond.filmstrip.media3.internal.route.LanePlans.planOf
import dev.jordond.filmstrip.media3.internal.route.LanePlans.videoEffects
import dev.jordond.filmstrip.media3.internal.transition.ThroughFillPass
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.geometry.placementOf
import dev.jordond.filmstrip.transform.internal.heldTail
import dev.jordond.filmstrip.transform.internal.layerWeightOf
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldStartWith
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.time.Duration

@OptIn(ExperimentalFilmstripApi::class)
class LayerCompositorSettingsTest {
  @BeforeTest
  fun stubUri() {
    mockkStatic(Uri::class)
    every { Uri.fromFile(any()) } returns mockk(relaxed = true)
    every { Uri.parse(any()) } returns mockk(relaxed = true)
  }

  @Test
  fun `every video sequence comes before every audio one with the primary's lanes first`() {
    val plan = planOf(clips(TransitionKind.Dissolve), layers = listOf(audioTrack(), layerTrack(1f)), audio = true)
    val composition = plan.lowered()

    plan.laneCompositorSettings().shouldNotBeNull().roles shouldBe
      listOf(SequenceRole(0, FIRST_LANE), SequenceRole(0, SECOND_LANE), SequenceRole(2, FIRST_LANE))
    composition.sequences.map { C.TRACK_TYPE_VIDEO in it.trackTypes } shouldBe listOf(true, true, true, false)
    composition.sequences[2].editedMediaItems.map { it.isGap } shouldStartWith listOf(true, false)
  }

  @Test
  fun `a layer ending before the primary is held to the primary's end`() {
    val plan = planOf(clips(TransitionKind.Dissolve), layers = listOf(layerTrack(1f)))
    val video = plan.lowered().sequences.filter { C.TRACK_TYPE_VIDEO in it.trackTypes }
    val layer = video.last().editedMediaItems.sumOf { it.durationUs }

    layer shouldBe outputSlotTime(THIRD.last + 1, RATE).inWholeMicroseconds
  }

  @Test
  fun `an audio primary lays a video sequence of gaps at index zero under a layer`() {
    val audio = audioTrack(FIRST.first..THIRD.last)
    val plan = planOf(audio.clips, layers = listOf(layerTrack(1f)), audio = true, primaryContent = TrackContent.Audio)
    val video = plan.lowered().sequences.filter { C.TRACK_TYPE_VIDEO in it.trackTypes }

    plan.laneCompositorSettings().shouldNotBeNull().roles shouldBe
      listOf(SequenceRole(0, FIRST_LANE), SequenceRole(1, FIRST_LANE))
    video shouldHaveSize 2
    video[0].editedMediaItems.all { it.isGap } shouldBe true
    video[0].editedMediaItems.sumOf { it.durationUs } shouldBe outputSlotTime(THIRD.last + 1, RATE).inWholeMicroseconds
    video[1].editedMediaItems.map { it.isGap } shouldStartWith listOf(true, false)
  }

  @Test
  fun `the program picks the primary's second lane by role and never a layer frame`() {
    val mixed = planOf(clips(TransitionKind.Dissolve), layers = listOf(layerTrack(1f))).laneCompositorSettings()
    val layered = planOf(listOf(clip(FIRST, lane = 0)), layers = listOf(layerTrack(1f))).laneCompositorSettings()

    mixed.primarySequenceOf(FIRST_LANE) shouldBe 0
    mixed.primarySequenceOf(SECOND_LANE) shouldBe 1
    mixed.shouldNotBeNull().roles[2] shouldBe SequenceRole(1, FIRST_LANE)
    layered.primarySequenceOf(FIRST_LANE) shouldBe 0
    layered.primarySequenceOf(SECOND_LANE).shouldBeNull()
    layered.shouldNotBeNull().roles[1] shouldBe SequenceRole(1, FIRST_LANE)
    null.primarySequenceOf(FIRST_LANE) shouldBe 0
    null.primarySequenceOf(SECOND_LANE).shouldBeNull()
  }

  @Test
  fun `a layer item never flattens the fill under a letterboxed primary`() {
    val square = Size(HEIGHT, HEIGHT)
    val primary = clip(FIRST, lane = 0, display = square, placement = placementOf(square, listOf(emptyList()), FRAME))
    val video = planOf(listOf(primary), layers = listOf(layerTrack(1f))).lowered().sequences

    video[0]
      .editedMediaItems
      .first()
      .videoEffects()
      .any { it is FillFlatten } shouldBe true
    video[1].editedMediaItems.forEach { item -> item.videoEffects().none { it is FillFlatten } shouldBe true }
  }

  @Test
  fun `a still layer lays one lane of its own and never flattens the fill`() {
    val square = Size(HEIGHT, HEIGHT)
    val primary = clip(FIRST, lane = 0, display = square, placement = placementOf(square, listOf(emptyList()), FRAME))
    val plan = planOf(listOf(primary), layers = listOf(layerTrack(1f, still = true)))
    val video = plan.lowered().sequences

    plan.laneCompositorSettings().shouldNotBeNull().roles shouldBe
      listOf(SequenceRole(0, FIRST_LANE), SequenceRole(1, FIRST_LANE))
    video shouldHaveSize 2
    video[1].editedMediaItems.filterNot { it.isGap }.forEach { item ->
      item.mediaItem.localConfiguration
        .shouldNotBeNull()
        .imageDurationMs shouldNotBe C.TIME_UNSET
      item.videoEffects().none { it is FillFlatten } shouldBe true
    }
  }

  @Test
  fun `a layer outlasting the primary holds the primary's last frame over the held tail`() {
    val primary = clip(FIRST, lane = 0)
    val plan = planOf(listOf(primary), layers = listOf(layerTrack(1f, FIRST.last - 1..THIRD.last)))
    val samples = (FIRST.first..FIRST.last).map { outputSlotTime(it, RATE) }
    val reads =
      Media3ClipReads(
        mapOf(ClipWindow(primary.source, primary.start, primary.end) to FrameBounds(samples, primary.end)),
      )
    val video = plan.lowered(reads).sequences

    plan.heldTail shouldBe FIRST.last + 1..THIRD.last
    val items = video[0].editedMediaItems
    items.map { it.isGap } shouldBe listOf(false, true)
    val kept = items[0].videoEffects().filterIsInstance<SlotHold>().single()
    val tail = items[1].videoEffects().filterIsInstance<SlotHold>().single()
    kept.firstsUs shouldBe samples.map { if (it == Duration.ZERO) 0L else it.inWholeMicroseconds + LANE_LEAD_US }
    tail.firstsUs.shouldBeEmpty()
    (tail.held === kept.held) shouldBe true
    items[1].durationUs shouldBe
      (outputSlotTime(THIRD.last + 1, RATE) - outputSlotTime(FIRST.last + 1, RATE)).inWholeMicroseconds
    items.flatMap { it.videoEffects() }.filterIsInstance<SlotRepeat>().shouldBeEmpty()
  }

  @Test
  fun `a primary with no frames read lays its held tail as a gap so it still ends with the composition`() {
    val plan = planOf(listOf(clip(FIRST, lane = 0)), layers = listOf(layerTrack(1f, FIRST.last - 1..THIRD.last)))
    val items = plan.lowered().sequences[0].editedMediaItems

    items.map { it.isGap } shouldBe listOf(false, true)
    items.last().durationUs shouldBe
      (outputSlotTime(THIRD.last + 1, RATE) - outputSlotTime(FIRST.last + 1, RATE))
        .inWholeMicroseconds
  }

  @Test
  fun `a held tail after a clip on the second lane shows the second lane`() {
    val mixed = clips(TransitionKind.Dissolve).take(2)
    val plan = planOf(mixed, layers = listOf(layerTrack(1f, SECOND.first..THIRD.last)))
    val settings = plan.laneCompositorSettings().shouldNotBeNull()

    plan.heldTail shouldBe SECOND.last + 1..THIRD.last
    plan.heldTail.forEach { slot -> settings.drawAt(slot, WIDTH, HEIGHT).shownLane shouldBe SECOND_LANE }
  }

  @Test
  fun `the layer steps land on the shared code for every difference at a translucent alpha and half opacity`() {
    val entries = layerSteps(HALF)
    val alphaCode = 153

    (0 until EIGHT_BIT_CODES).forEach { from ->
      (0 until EIGHT_BIT_CODES).forEach { to ->
        val at = (alphaCode * CODE_DIFFERENCES + to - from + EIGHT_BIT_CODES - 1) * 2
        val stored = (entries[at].toInt() and 0xFF) + (entries[at + 1].toInt() and 0xFF) * EIGHT_BIT_CODES
        from + stored - (EIGHT_BIT_CODES - 1) shouldBe dissolvedCode(from, to, layerWeightOf(HALF, alphaCode / 255.0))
      }
    }
  }

  @Test
  fun `a slot outside the layer's slots or at weight zero draws no layer`() {
    val shown = planOf(listOf(clip(FIRST, lane = 0)), layers = listOf(layerTrack(HALF))).laneCompositorSettings()
    val hidden = planOf(listOf(clip(FIRST, lane = 0)), layers = listOf(layerTrack(0f))).laneCompositorSettings()

    shown.shouldNotBeNull().layers.drawsAt(SECOND.first - 1) shouldBe emptyList()
    shown.layers.drawsAt(SECOND.last + 1) shouldBe emptyList()
    shown.layers.drawsAt(SECOND.first).map { it.opacity } shouldBe listOf(HALF)
    hidden.shouldNotBeNull().layers.drawsAt(SECOND.first) shouldBe emptyList()
  }

  @Test
  fun `two layers draw in list order with their own scissor and opacity`() {
    val plan = planOf(listOf(clip(FIRST, lane = 0)), layers = listOf(layerTrack(HALF), layerTrack(1f)))
    val settings = plan.laneCompositorSettings().shouldNotBeNull()

    settings.layerDrawsAt(outputSlotTime(SECOND.first, RATE).inWholeMicroseconds) shouldBe
      listOf(1, 2).map { index ->
        val layer = checkNotNull(plan.tracks[index].layer)
        LayerDraw(index, layer.pixelRectIn(FRAME), layer.opacity)
      }
  }

  @Test
  fun `a layer moves the primary's colour edges off the composite onto the primary's items`() {
    val faded =
      clip(FIRST, lane = 0, transitionIn = edge(TransitionKind.Dissolve, FIRST.first..FIRST.first + 5, colour = true))
    val alone = planOf(listOf(faded))
    val layered = planOf(listOf(faded), layers = listOf(layerTrack(1f)))

    alone.compositionVideoEffects(route = Media3Route.TwoInput).count { it is ThroughFillPass } shouldBe 1
    layered.compositionVideoEffects(route = Media3Route.TwoInput).none { it is ThroughFillPass } shouldBe true
    val primary =
      layered
        .lowered()
        .sequences[0]
        .editedMediaItems
        .first()
        .videoEffects()
    primary.last().shouldBeInstanceOf<ThroughFillPass>()
    layered.lowered().sequences[1].editedMediaItems.none { item ->
      item.videoEffects().any { it is ThroughFillPass }
    } shouldBe true
  }

  private companion object {
    const val HALF = 0.5f
  }
}
