package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.transform.internal.ExportDriver
import dev.jordond.filmstrip.transform.internal.PlannerFixture
import dev.jordond.filmstrip.transform.internal.composition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.shouldBeRefusedFor
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class)
class TransitionPlanTest {
  private val fixture = PlannerFixture()
  private val dissolve = Transition(TransitionKind.Dissolve, 1.seconds)
  private val fadeThrough = Transition(TransitionKind.FadeThrough(), 1.seconds)
  private val tinted =
    object : EffectSpec {
      override val id = EffectId("test.tinted")
    }

  private val defaultDriver =
    object : ExportDriver {
      override suspend fun capabilities(): DeviceCapabilities = fixture.device()

      override fun renderCapabilities(
        outputSize: Size,
        hdr: Boolean,
      ): RenderCapabilities = error("unused")

      override fun unclaimed(specId: EffectId): String = "unused"

      override fun export(
        resolved: ResolvedComposition,
        to: MediaSink,
      ): Flow<ExportStatus> = emptyFlow()
    }

  private fun video(): Clip = fixture.clip(audioRate = AUDIO_RATE)

  private fun asksOf(
    edit: Composition,
    streams: Streams = Streams(keepVideo = true, keepAudio = true),
    hdrTransfer: HdrTransfer? = null,
  ): List<PlacedTransitionAsk> {
    val ask = Ask(ExportSpec(), fixture.device(), fixture.infos(edit), undecodable = emptyMap())
    val tracks =
      fixture
        .planner()
        .negotiate(edit, ask)
        .composition
        .shouldNotBeNull()
        .tracks
    return transitionAsksOf(tracks, edit, streams, ask, hdrTransfer)
  }

  private fun Composition.shapes() = asksOf(this).map { it.ask.shape }

  @Test
  fun `a first clip transition in asks about a colour`() {
    composition(video().withTransitionIn(dissolve)).shapes() shouldBe listOf(TransitionShape.WithColour)
  }

  @Test
  fun `a last clip transition out asks about a colour`() {
    composition(video().withTransitionOut(dissolve)).shapes() shouldBe listOf(TransitionShape.WithColour)
  }

  @Test
  fun `a fade through asks about a colour even between two videos`() {
    composition(video(), video().withTransitionIn(fadeThrough)).shapes() shouldBe listOf(TransitionShape.WithColour)
  }

  @Test
  fun `a dissolve between two videos asks about videos and sound`() {
    val ask = asksOf(composition(video(), video().withTransitionIn(dissolve))).single().ask

    ask.shape shouldBe TransitionShape.BetweenVideos
    ask.overlapsSound shouldBe true
    ask.drawsPicture shouldBe true
  }

  @Test
  fun `a dissolve between silent videos does not overlap sound`() {
    val edit = composition(fixture.clip(), fixture.clip().withTransitionIn(dissolve))

    asksOf(edit).single().ask.overlapsSound shouldBe false
  }

  @Test
  fun `a dissolve between a video and a still asks about a still`() {
    composition(video(), fixture.imageClip().withTransitionIn(dissolve)).shapes() shouldBe
      listOf(TransitionShape.WithStill)
    composition(fixture.imageClip(), video().withTransitionIn(dissolve)).shapes() shouldBe
      listOf(TransitionShape.WithStill)
  }

  @Test
  fun `a dissolve between two stills asks about a still`() {
    composition(fixture.imageClip(), fixture.imageClip().withTransitionIn(dissolve)).shapes() shouldBe
      listOf(TransitionShape.WithStill)
  }

  @Test
  fun `a dissolve beside a solid with an effect asks about a still`() {
    val solid = fixture.solidClip().withEffects(listOf(tinted))

    composition(video(), solid.withTransitionIn(dissolve)).shapes() shouldBe listOf(TransitionShape.WithStill)
  }

  @Test
  fun `a dissolve beside a plain solid asks about a colour`() {
    composition(video(), fixture.solidClip().withTransitionIn(dissolve)).shapes() shouldBe
      listOf(TransitionShape.WithColour)
    composition(fixture.solidClip(), video().withTransitionIn(dissolve)).shapes() shouldBe
      listOf(TransitionShape.WithColour)
  }

  @Test
  fun `a dissolve between a video and a solid that did not fold asks about a still`() {
    val solid = fixture.solidClip().withTransitionIn(dissolve)

    composition(video(), solid).withEffects(listOf(Brightness(0.5f))).shapes() shouldBe
      listOf(TransitionShape.WithStill)
  }

  @Test
  fun `a transition that folds is refused through the colour ask`() {
    val asked = mutableListOf<TransitionAsk>()

    fixture.plan(
      composition(video(), fixture.solidClip().withTransitionIn(dissolve)),
      transitionLimit = { ask -> asked.add(ask).let { null } },
    )

    asked.single().shape shouldBe TransitionShape.WithColour
  }

  @Test
  fun `a dissolve on an audio track draws no picture`() {
    val edit =
      Composition(
        listOf(
          Track(listOf(video())),
          Track(listOf(video(), video().withTransitionIn(dissolve)), TrackContent.Audio),
        ),
      )

    asksOf(edit).single().ask.drawsPicture shouldBe false
  }

  @Test
  fun `a plan that drops video draws no picture`() {
    val edit = composition(video(), video().withTransitionIn(dissolve))

    asksOf(edit, Streams(keepVideo = false, keepAudio = true)).single().ask.drawsPicture shouldBe false
  }

  @Test
  fun `hdr is true only when the grade is kept`() {
    val edit = composition(video(), video().withTransitionIn(dissolve))

    asksOf(edit, hdrTransfer = HdrTransfer.Hlg).single().ask.hdr shouldBe true
    asksOf(edit, hdrTransfer = HdrTransfer.Pq).single().ask.hdr shouldBe true
    asksOf(edit).single().ask.hdr shouldBe false
  }

  @Test
  fun `the ask carries the transfer of the kept grade`() {
    val edit = composition(video(), video().withTransitionIn(dissolve))

    HdrTransfer.entries.forEach { transfer ->
      asksOf(edit, hdrTransfer = transfer).single().ask.hdrTransfer shouldBe transfer
    }
  }

  @Test
  fun `two equal edges ask once and a different one asks again`() {
    val edit =
      composition(
        video(),
        video().withTransitionIn(dissolve),
        video().withTransitionIn(dissolve),
        video().withTransitionIn(fadeThrough),
      )

    asksOf(edit).map { it.clipIndex } shouldBe listOf(1, 3)
  }

  @Test
  fun `a planner asks its limit once per distinct ask`() {
    val asked = mutableListOf<TransitionAsk>()
    val edit = composition(video(), video().withTransitionIn(dissolve), video().withTransitionIn(dissolve))

    fixture.plan(edit, transitionLimit = { ask -> asked.add(ask).let { null } })

    asked shouldHaveSize 1
  }

  @Test
  fun `a kept hdr grade reaches the limit`() {
    val asked = mutableListOf<TransitionAsk>()
    val edit =
      composition(
        fixture.clip(hdr = HdrTransfer.Pq),
        fixture.clip(hdr = HdrTransfer.Pq).withTransitionIn(dissolve),
      )

    fixture.plan(edit, device = fixture.device(hdr = true), transitionLimit = { ask -> asked.add(ask).let { null } })

    asked.single().hdr shouldBe true
  }

  @Test
  fun `a limit that answers refuses with its text and the first edge`() {
    val edit = composition(video(), video().withTransitionIn(dissolve), video().withTransitionIn(dissolve))

    val refusal =
      fixture
        .plan(edit, transitionLimit = { TEXT })
        .shouldBeInstanceOf<Verdict.Incapable>()
        .reasons
        .single()

    refusal.shouldBeRefusedFor(CompositionProblem.TransitionUnsupported, 0, 1).message shouldBe TEXT
  }

  @Test
  fun `a limit that answers nothing plans`() {
    val edit = composition(video(), video().withTransitionIn(dissolve))

    fixture.plan(edit, transitionLimit = { null }).shouldBeInstanceOf<Verdict.Capable>()
  }

  @Test
  fun `a plan without a transition never asks`() {
    val asked = mutableListOf<TransitionAsk>()

    fixture
      .plan(composition(video(), video()), transitionLimit = { ask -> asked.add(ask).let { TEXT } })
      .shouldBeInstanceOf<Verdict.Capable>()

    asked shouldHaveSize 0
  }

  @Test
  fun `the driver default refuses every ask with the unsupported text`() {
    val ask = TransitionAsk(TransitionKind.Dissolve, TransitionShape.WithColour, true, false, null)

    defaultDriver.transitionLimit(ask) shouldBe TRANSITION_UNSUPPORTED
  }

  @Test
  fun `the driver default refuses a wipe a slide and a push on every shape`() {
    TransitionEdge.entries.forEach { edge ->
      listOf(TransitionKind.Wipe(edge), TransitionKind.Slide(edge), TransitionKind.Push(edge)).forEach { kind ->
        TransitionShape.entries.forEach { shape ->
          defaultDriver.transitionLimit(TransitionAsk(kind, shape, true, true, null)) shouldBe TRANSITION_UNSUPPORTED
        }
      }
    }
  }

  @Test
  fun `a wipe a slide and a push reach the limit with their kind`() {
    val asked = mutableListOf<TransitionAsk>()
    val kinds =
      listOf(
        TransitionKind.Wipe(TransitionEdge.Top),
        TransitionKind.Slide(TransitionEdge.End),
        TransitionKind.Push(TransitionEdge.Bottom),
      )
    val edit = composition(video(), *kinds.map { video().withTransitionIn(Transition(it, 1.seconds)) }.toTypedArray())

    fixture.plan(edit, transitionLimit = { ask -> asked.add(ask).let { null } }).shouldBeInstanceOf<Verdict.Capable>()

    asked.map { it.kind } shouldBe kinds
    asked.map { it.shape }.toSet() shouldBe setOf(TransitionShape.BetweenVideos)
  }

  private companion object {
    const val AUDIO_RATE = 48_000
    const val TEXT = "no transitions here"
  }
}
