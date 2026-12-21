package dev.jordond.filmstrip.media3.internal.route

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.VideoCompositorSettings
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media3.internal.UnwrappedEffects
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.media3.internal.compositionVideoEffects
import dev.jordond.filmstrip.media3.internal.isGap
import dev.jordond.filmstrip.media3.internal.preview.toMedia3Preview
import dev.jordond.filmstrip.media3.internal.route.LanePlans.EASING
import dev.jordond.filmstrip.media3.internal.route.LanePlans.FIRST
import dev.jordond.filmstrip.media3.internal.route.LanePlans.HEIGHT
import dev.jordond.filmstrip.media3.internal.route.LanePlans.RATE
import dev.jordond.filmstrip.media3.internal.route.LanePlans.SECOND_ALONE
import dev.jordond.filmstrip.media3.internal.route.LanePlans.THIRD
import dev.jordond.filmstrip.media3.internal.route.LanePlans.WIDTH
import dev.jordond.filmstrip.media3.internal.route.LanePlans.clip
import dev.jordond.filmstrip.media3.internal.route.LanePlans.clips
import dev.jordond.filmstrip.media3.internal.route.LanePlans.edge
import dev.jordond.filmstrip.media3.internal.route.LanePlans.extentFrom
import dev.jordond.filmstrip.media3.internal.route.LanePlans.layerTrack
import dev.jordond.filmstrip.media3.internal.route.LanePlans.lowered
import dev.jordond.filmstrip.media3.internal.route.LanePlans.middle
import dev.jordond.filmstrip.media3.internal.route.LanePlans.planOf
import dev.jordond.filmstrip.media3.internal.route.LanePlans.quarters
import dev.jordond.filmstrip.media3.internal.route.LanePlans.settingsOf
import dev.jordond.filmstrip.media3.internal.toMedia3
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.slideOffsetPx
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.transform.internal.wipeEdgePx
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import kotlin.test.BeforeTest
import kotlin.test.Test

@OptIn(ExperimentalFilmstripApi::class)
class LaneCompositorSettingsTest {
  @BeforeTest
  fun stubUri() {
    mockkStatic(Uri::class)
    every { Uri.fromFile(any()) } returns mockk(relaxed = true)
    every { Uri.parse(any()) } returns mockk(relaxed = true)
  }

  @Test
  fun `a dissolve reads the shared progress with the incoming clip on the upper lane`() {
    val settings = settingsOf(TransitionKind.Dissolve)
    val window = settings.windows[1]
    window.incomingLane shouldBe FIRST_LANE

    window.quarters().forEach { slot ->
      val draw = settings.drawAt(slot, WIDTH, HEIGHT)
      draw.mode shouldBe LaneDrawMode.Dissolve
      draw.incomingLane shouldBe FIRST_LANE
      draw.progress shouldBe transitionProgressAt(slot, window.slots, EASING)
    }
  }

  @Test
  fun `a dissolve reads the shared progress with the incoming clip on the lower lane`() {
    val settings = settingsOf(TransitionKind.Dissolve)
    val window = settings.windows[0]
    window.incomingLane shouldBe SECOND_LANE

    window.quarters().forEach { slot ->
      val draw = settings.drawAt(slot, WIDTH, HEIGHT)
      draw.incomingLane shouldBe SECOND_LANE
      draw.progress shouldBe transitionProgressAt(slot, window.slots, EASING)
    }
  }

  @Test
  fun `the dissolved codes are the shared code for every pair at a mid window progress`() {
    val window = settingsOf(TransitionKind.Dissolve).windows[0]
    val progress = transitionProgressAt(window.quarters()[1], window.slots, EASING)
    val codes = dissolvedCodes(progress)

    listOf(0, 37, 128, 201, 255).forEach { from ->
      listOf(0, 64, 129, 230, 255).forEach { to ->
        (codes[from * EIGHT_BIT_CODES + to].toInt() and 0xFF) shouldBe dissolvedCode(from, to, progress)
      }
    }
  }

  @Test
  fun `outside a window the lane holding the only clip shows`() {
    val settings = settingsOf(TransitionKind.Dissolve)

    settings.drawAt(FIRST.first, WIDTH, HEIGHT) shouldBe LaneDraw(LaneDrawMode.Show, shownLane = FIRST_LANE)
    settings.drawAt(SECOND_ALONE, WIDTH, HEIGHT) shouldBe LaneDraw(LaneDrawMode.Show, shownLane = SECOND_LANE)
    settings.drawAt(THIRD.last, WIDTH, HEIGHT) shouldBe LaneDraw(LaneDrawMode.Show, shownLane = FIRST_LANE)
  }

  @Test
  fun `a plan with no lanes shows the upper lane on every frame`() {
    null.laneDrawAt(0L, WIDTH, HEIGHT) shouldBe LaneDraw(LaneDrawMode.Show)
  }

  @Test
  fun `a wipe edge sits where the shared function puts it in the middle of the window`() {
    TransitionEdge.entries.forEach { from ->
      val settings = settingsOf(TransitionKind.Wipe(from))
      settings.windows.forEach { window ->
        val slot = window.middle()
        val extent = extentFrom(from)
        val draw = settings.drawAt(slot, WIDTH, HEIGHT)
        val geometry = draw.geometry.shouldNotBeNull()

        draw.mode shouldBe LaneDrawMode.Wipe
        geometry.extentPx shouldBe extent
        geometry.edgePx shouldBe wipeEdgePx(transitionProgressAt(slot, window.slots, EASING), extent)
      }
    }
  }

  @Test
  fun `a slide and a push offset sit where the shared function puts them in the middle of the window`() {
    TransitionEdge.entries.forEach { from ->
      listOf(TransitionKind.Slide(from) to LaneDrawMode.Slide, TransitionKind.Push(from) to LaneDrawMode.Push)
        .forEach { (kind, mode) ->
          val settings = settingsOf(kind)
          settings.windows.forEach { window ->
            val slot = window.middle()
            val extent = extentFrom(from)
            val draw = settings.drawAt(slot, WIDTH, HEIGHT)

            draw.mode shouldBe mode
            draw.geometry.shouldNotBeNull().edgePx shouldBe
              slideOffsetPx(transitionProgressAt(slot, window.slots, EASING), extent)
          }
        }
    }
  }

  @Test
  fun `a mix carries the kept transfer so a kept HLG dissolve mixes in light`() {
    val slot = settingsOf(TransitionKind.Dissolve).windows[0].middle()

    settingsOf(TransitionKind.Dissolve, HdrTransfer.Hlg).drawAt(slot, WIDTH, HEIGHT).transfer shouldBe HdrTransfer.Hlg
    settingsOf(TransitionKind.Dissolve).drawAt(slot, WIDTH, HEIGHT).transfer.shouldBeNull()
  }

  @Test
  fun `a track with no clip on the lower lane lays no lanes`() {
    planOf(listOf(clip(FIRST, lane = 0))).laneCompositorSettings().shouldBeNull()
  }

  @Test
  fun `a plan with one picture on one lane draws one picture`() {
    planOf(listOf(clip(FIRST, lane = 0))).drawsTwoPictures shouldBe false
  }

  @Test
  fun `a plan mixing two clips draws two pictures`() {
    planOf(clips(TransitionKind.Dissolve)).drawsTwoPictures shouldBe true
  }

  @Test
  fun `a plan with a layer draws two pictures at every opacity`() {
    listOf(1f, 0.5f, 0f).forEach { opacity ->
      planOf(listOf(clip(FIRST, lane = 0)), layers = listOf(layerTrack(opacity))).drawsTwoPictures shouldBe true
    }
  }

  @Test
  fun `the frame processor route lays one video sequence per lane over the whole track`() {
    val composition = lowered(Media3Route.TwoInput, TransitionKind.Dissolve)
    val video = composition.sequences.filter { C.TRACK_TYPE_VIDEO in it.trackTypes }

    video shouldHaveSize 2
    video[FIRST_LANE].editedMediaItems.map { it.isGap } shouldBe listOf(false, true, false)
    video[SECOND_LANE].editedMediaItems.map { it.isGap } shouldBe listOf(true, false, true)
    video.forEach { sequence ->
      sequence.editedMediaItems.sumOf { it.durationUs } shouldBe
        outputSlotTime(THIRD.last + 1, RATE).inWholeMicroseconds
    }
    composition.videoCompositorSettings.shouldBeInstanceOf<LaneCompositorSettings>()
  }

  @Test
  fun `the single input route lays one video sequence and the default compositor`() {
    val composition =
      planOf(listOf(clip(FIRST, lane = 0))).toMedia3(
        UnwrappedEffects,
        Media3ClipReads.None,
        ownsAudioSpeed = true,
        exactLengths = true,
        route = Media3Route.Single,
      )

    composition.sequences.filter { C.TRACK_TYPE_VIDEO in it.trackTypes } shouldHaveSize 1
    composition.videoCompositorSettings shouldBeSameInstanceAs VideoCompositorSettings.DEFAULT
  }

  @Test
  fun `the frame processor route adds no pass to the composition chain for lanes`() {
    planOf(clips(TransitionKind.Dissolve), HdrTransfer.Hlg)
      .compositionVideoEffects(route = Media3Route.TwoInput)
      .map { it::class } shouldBe listOf(HlgSignalPass::class)
  }

  @Test
  fun `a readback inside a window draws the lower lane first and mixes it into the upper lane's chain`() {
    val window = settingsOf(TransitionKind.Dissolve).windows.first()
    val preview = planOf(clips(TransitionKind.Dissolve)).toMedia3Preview(Media3ClipReads.None, Media3Route.TwoInput)

    window.quarters().forEach { slot ->
      val readback = preview.readbackAt(outputSlotTime(slot, RATE), revision = 1).shouldNotBeNull()
      val partner = readback.mixedIn.single()

      withClue("slot $slot") {
        readback.span.lane shouldBe FIRST_LANE
        partner.span.lane shouldBe SECOND_LANE
        readback.effects.count { it is LaneMix } shouldBe 1
        partner.effects.count { it is LaneCapture } shouldBe 1
        partner.effects.none { it is LaneMix } shouldBe true
        partner.mixedIn shouldBe emptyList()
      }
    }
  }

  @Test
  fun `a readback outside a window reads the lane holding the only clip alone`() {
    val preview = planOf(clips(TransitionKind.Dissolve)).toMedia3Preview(Media3ClipReads.None, Media3Route.TwoInput)

    val first = preview.readbackAt(outputSlotTime(FIRST.first, RATE), revision = 1).shouldNotBeNull()
    val second = preview.readbackAt(outputSlotTime(SECOND_ALONE, RATE), revision = 1).shouldNotBeNull()

    first.span.lane shouldBe FIRST_LANE
    first.mixedIn shouldBe emptyList()
    second.span.lane shouldBe SECOND_LANE
    second.mixedIn shouldBe emptyList()
    (first.effects + second.effects).none { it is LaneMix || it is LaneCapture } shouldBe true
  }
}
