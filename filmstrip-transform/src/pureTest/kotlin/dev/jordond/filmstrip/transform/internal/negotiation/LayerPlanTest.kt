package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.transform.internal.ExportDriver
import dev.jordond.filmstrip.transform.internal.PlannerFixture
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.shouldBeRefusedFor
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlin.test.Test

class LayerPlanTest {
  private val fixture = PlannerFixture()
  private val rect = NormalizedRect(0.5f, 0.5f, 0.9f, 0.9f)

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

  @Test
  fun aPlacedPrimaryIsRefusedOnTrackZero() {
    val edit = Composition(listOf(Track(listOf(fixture.clip()), placement = LayerPlacement(rect))))

    val error =
      fixture
        .plan(edit)
        .shouldBeInstanceOf<Verdict.Incapable>()
        .reasons
        .single()

    error.shouldBeRefusedFor(CompositionProblem.PrimaryTrackPlaced, 0)
  }

  @Test
  fun aSecondVideoTrackPlansAndTheDriverDefaultRefusesIt() {
    val edit = layered(Track(listOf(fixture.clip(audioRate = AUDIO_RATE)), placement = LayerPlacement(rect)))

    fixture.plan(edit).shouldBeInstanceOf<Verdict.Capable>()
    val error =
      fixture
        .plan(edit, layerLimit = defaultDriver::layerLimit)
        .shouldBeInstanceOf<Verdict.Incapable>()
        .reasons
        .single()
    error.shouldBeRefusedFor(CompositionProblem.BackendLimit, 1).message shouldBe LAYER_UNSUPPORTED
  }

  @Test
  fun anAudioOnlyBedIsNoLayerOnTheDefaultDriverToo() {
    val asked = mutableListOf<LayerAsk>()
    val edit = layered(Track(listOf(fixture.audioOnlyClip())))

    fixture
      .plan(edit, layerLimit = {
        asked += it
        null
      })
      .shouldBeInstanceOf<Verdict.Capable>()
    fixture.plan(edit, layerLimit = defaultDriver::layerLimit).shouldBeInstanceOf<Verdict.Capable>()
    asked.shouldBeEmpty()
  }

  @Test
  fun anSdrLayerAsksForNothingPending() {
    val asked = mutableListOf<LayerAsk>()

    fixture.plan(layered(Track(listOf(fixture.clip()))), layerLimit = {
      asked += it
      null
    })

    asked shouldContainExactly listOf(LayerAsk(hdrTransfer = null))
  }

  @Test
  fun aKeptHdrGradeAsksWithHdr() {
    val asked = mutableListOf<LayerAsk>()
    val edit =
      Composition(
        listOf(
          Track(listOf(fixture.clip(hdr = HdrTransfer.Pq))),
          Track(listOf(fixture.clip(hdr = HdrTransfer.Pq)), content = TrackContent.Video),
        ),
      )

    fixture.plan(edit, device = fixture.device(hdr = true), layerLimit = {
      asked += it
      null
    })

    asked shouldContainExactly listOf(LayerAsk(hdrTransfer = HdrTransfer.Pq))
  }

  @Test
  fun twoEqualLayersAskOnce() {
    val asked = mutableListOf<LayerAsk>()
    val edit =
      Composition(
        listOf(Track(listOf(fixture.clip())), Track(listOf(fixture.clip())), Track(listOf(fixture.clip()))),
      )

    fixture.plan(edit, layerLimit = {
      asked += it
      null
    })

    asked shouldContainExactly listOf(LayerAsk(hdrTransfer = null))
  }

  private fun layered(layer: Track): Composition = Composition(listOf(Track(listOf(fixture.clip())), layer))

  private companion object {
    const val AUDIO_RATE = 48_000
  }
}
