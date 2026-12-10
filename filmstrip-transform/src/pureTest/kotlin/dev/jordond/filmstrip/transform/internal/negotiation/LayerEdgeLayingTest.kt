package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.PlannerFixture
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class LayerEdgeLayingTest {
  private val fixture = PlannerFixture()
  private val spec = ExportSpec().withFrameRate(FrameRate.ntsc(30))
  private val rect = NormalizedRect(0.5f, 0.5f, 0.9f, 0.9f)
  private val coral = ArgbColor(0xFFFF7F50.toInt())

  private fun clip(length: Duration = 4.seconds): Clip = fixture.clip(duration = length)

  private fun dissolve(duration: Duration = 1.seconds) = Transition(TransitionKind.Dissolve, duration)

  private fun resolve(
    primary: Track,
    layer: Track,
  ): ResolvedComposition {
    val edit = Composition(listOf(primary, layer))
    return fixture
      .planner()
      .negotiate(edit, Ask(spec, fixture.device(), fixture.infos(edit), undecodable = emptyMap()))
      .composition
      .shouldNotBeNull()
  }

  private fun layerOf(
    vararg clips: Clip,
    looping: Boolean = false,
  ) = Track(clips.toList(), placement = LayerPlacement(rect), looping = looping)

  private fun partnerOf(edge: dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition?): TransitionPartner =
    edge.shouldNotBeNull().partner

  @Test
  fun aLayersFirstDissolveAndLastWipePartnerBeneath() {
    val layer =
      layerOf(
        clip().withTransitionIn(dissolve()),
        clip().withTransitionOut(Transition(TransitionKind.Wipe(TransitionEdge.Start), 1.seconds)),
      )
    val clips = resolve(Track(listOf(clip(10.seconds))), layer).tracks[1].clips

    partnerOf(clips.first().transitionIn) shouldBe TransitionPartner.Beneath
    partnerOf(clips.last().transitionOut) shouldBe TransitionPartner.Beneath
  }

  @Test
  fun aSolidLayerKeepsItsTransitionIn() {
    val layer = layerOf(fixture.solidClip(coral, 4.seconds).withTransitionIn(dissolve()))
    val clips = resolve(Track(listOf(clip(10.seconds))), layer).tracks[1].clips

    partnerOf(clips.first().transitionIn) shouldBe TransitionPartner.Beneath
  }

  @Test
  fun aShortSolidLayerThatStartsLaterKeepsItsTransitionIn() {
    val solid = fixture.solidClip(coral, 400.milliseconds).withTransitionIn(dissolve(300.milliseconds))
    val layer = Track(listOf(solid), placement = LayerPlacement(rect), start = 300.milliseconds)
    val primary = Track(listOf(fixture.solidClip(ArgbColor.Black, 1.seconds), clip(2.seconds)))
    val clips = resolve(primary, layer).tracks[1].clips

    partnerOf(clips.first().transitionIn) shouldBe TransitionPartner.Beneath
  }

  @Test
  fun aLayerDissolveAsksTheBackendForOverBeneath() {
    val edit = Composition(listOf(Track(listOf(clip(10.seconds))), layerOf(clip().withTransitionIn(dissolve()))))
    val ask = Ask(spec, fixture.device(), fixture.infos(edit), undecodable = emptyMap())
    val tracks =
      fixture
        .planner()
        .negotiate(edit, ask)
        .composition
        .shouldNotBeNull()
        .tracks

    transitionAsksOf(tracks, edit, Streams(keepVideo = true, keepAudio = false), ask, null)
      .map { it.ask.shape } shouldBe listOf(TransitionShape.OverBeneath)
  }

  @Test
  fun aFadeThroughOnALayerKeepsItsColour() {
    val fade = Transition(TransitionKind.FadeThrough(coral), 1.seconds)
    val clips = resolve(Track(listOf(clip(10.seconds))), layerOf(clip().withTransitionIn(fade))).tracks[1].clips

    partnerOf(clips.first().transitionIn).shouldBeInstanceOf<TransitionPartner.Colour>().color shouldBe coral
  }

  @Test
  fun thePrimaryStillPartnersTheGapColour() {
    val primary = Track(listOf(clip(10.seconds).withTransitionIn(dissolve())))
    val clips = resolve(primary, layerOf(clip().withTransitionIn(dissolve()))).tracks[0].clips

    partnerOf(clips.first().transitionIn).shouldBeInstanceOf<TransitionPartner.Colour>()
  }

  @Test
  fun aLoopingLayerPartnersBeneathAtPassZeroAndClipOnWraps() {
    val layer = layerOf(clip(3.seconds).withTransitionIn(dissolve()), clip(3.seconds), looping = true)
    val clips: List<ResolvedClip> = resolve(Track(listOf(clip(10.seconds))), layer).tracks[1].clips

    partnerOf(clips[0].transitionIn) shouldBe TransitionPartner.Beneath
    partnerOf(clips[2].transitionIn).shouldBeInstanceOf<TransitionPartner.Clip>()
    clips.last().transitionOut.shouldBeNull()
  }
}
