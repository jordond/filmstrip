package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.edit.stillHold
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.PlannerFixture
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.layerSlotsOf
import dev.jordond.filmstrip.transform.internal.shouldBeRefusedFor
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class StillLayerPlanTest {
  private val fixture = PlannerFixture()
  private val encodesHdr = fixture.device(hdr = true)

  @Test
  fun aStillOnASecondVideoTrackLaysALayerAndAsksOnce() {
    val asked = mutableListOf<LayerAsk>()
    val edit = overPrimary(Track(listOf(fixture.imageClip())))

    fixture
      .plan(edit, layerLimit = {
        asked += it
        null
      })
      .shouldBeInstanceOf<Verdict.Capable>()

    asked shouldContainExactly listOf(LayerAsk(hdrTransfer = null, transitions = false, looping = false))
    fixture
      .resolve(edit)
      .tracks[1]
      .layer
      .shouldNotBeNull()
  }

  @Test
  fun aStillOnAnAudioTrackIsNoLayerAndAsksNothing() {
    val asked = mutableListOf<LayerAsk>()
    val edit = overPrimary(Track(listOf(fixture.imageClip()), content = TrackContent.Audio))

    fixture
      .plan(edit, layerLimit = {
        asked += it
        null
      })
      .shouldBeInstanceOf<Verdict.Capable>()

    asked.shouldBeEmpty()
  }

  @Test
  fun aStillLayerOverAnAudioOnlyPrimaryIsRefusedForNoPrimaryVideo() {
    val edit =
      Composition(
        listOf(
          Track(listOf(fixture.audioOnlyClip()), content = TrackContent.Audio),
          Track(listOf(fixture.imageClip())),
        ),
      )

    fixture
      .plan(edit)
      .shouldBeInstanceOf<Verdict.Incapable>()
      .reasons
      .single()
      .shouldBeRefusedFor(CompositionProblem.NoPrimaryVideo, 0)
  }

  @Test
  fun aTrimAndASpeedOnAStillLayerAreOneHold() {
    val trim = TimeRange(500.milliseconds, 2_500.milliseconds)
    val still = fixture.imageClip(duration = 3.seconds, trim = trim).withSpeed(2.0)
    val resolved = fixture.resolve(overPrimary(Track(listOf(still))))
    val rate = resolved.output.frameRate

    val hold = stillHold(3.seconds, trim)
    val slots = resolved.tracks[1].layerSlotsOf(rate)

    slots shouldContainExactly listOf(outputSlotsOf(TimeRange(0.seconds, hold), rate))
  }

  @Test
  fun aKeptPqGradeBesideAStillLayerIsMixedGrades() {
    val edit = pqPrimaryWith(fixture.imageClip())

    val reason =
      fixture
        .plan(edit, ExportSpec(hdr = HdrMode.KeepHdr), device = encodesHdr)
        .shouldBeInstanceOf<Verdict.Incapable>()
        .reasons
        .single()

    reason.message shouldStartWith
      "These sources do not share one HDR transfer, so no single grade describes the output. Use"
  }

  @Test
  fun anAutoGradeBesideAStillLayerToneMapsAndRefusesNoLayer() {
    val edit = pqPrimaryWith(fixture.imageClip())

    fixture.resolve(edit).hdr shouldBe ResolvedHdr.ToneMap
    fixture.plan(edit, layerLimit = ::layerLimit).shouldBeInstanceOf<Verdict.Degraded>()
  }

  @Test
  fun aLoopingStillLayerAsksWithLoopingAndIsRefused() {
    val asked = mutableListOf<LayerAsk>()
    val edit = overPrimary(Track(listOf(fixture.imageClip(duration = 1.seconds)), looping = true))

    fixture.plan(edit, layerLimit = {
      asked += it
      null
    })

    asked shouldContainExactly listOf(LayerAsk(hdrTransfer = null, transitions = false, looping = true))
    layerLimit(asked.single()) shouldBe LAYER_LOOPING_PENDING
  }

  @Test
  fun aTransitionOnAStillLayerClipAsksWithTransitions() {
    val dissolve = Transition(TransitionKind.Dissolve, 500.milliseconds)
    val asked = mutableListOf<LayerAsk>()
    val edit = overPrimary(Track(listOf(fixture.imageClip(), fixture.imageClip().withTransitionIn(dissolve))))

    fixture.plan(edit, layerLimit = {
      asked += it
      null
    })

    asked shouldContainExactly listOf(LayerAsk(hdrTransfer = null, transitions = true, looping = false))
    layerLimit(asked.single()) shouldBe LAYER_TRANSITIONS_PENDING
  }

  private fun overPrimary(layer: Track): Composition = Composition(listOf(Track(listOf(fixture.clip())), layer))

  private fun pqPrimaryWith(still: Clip): Composition =
    Composition(listOf(Track(listOf(fixture.clip(hdr = HdrTransfer.Pq))), Track(listOf(still))))
}
