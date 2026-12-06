package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.negotiation.TRANSITION_HDR_PENDING
import dev.jordond.filmstrip.transform.internal.negotiation.TRANSITION_UNSUPPORTED
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.transform.internal.videoSlots
import dev.jordond.filmstrip.webcodecs.BrowserPlanSupport.DEVICE
import dev.jordond.filmstrip.webcodecs.BrowserPlanSupport.FILLER
import dev.jordond.filmstrip.webcodecs.BrowserPlanSupport.HDR_DEVICE
import dev.jordond.filmstrip.webcodecs.BrowserPlanSupport.HDR_SPEC
import dev.jordond.filmstrip.webcodecs.BrowserPlanSupport.RATED_SPEC
import dev.jordond.filmstrip.webcodecs.BrowserPlanSupport.SOURCE
import dev.jordond.filmstrip.webcodecs.BrowserPlanSupport.infoOf
import dev.jordond.filmstrip.webcodecs.internal.BrowserRender
import dev.jordond.filmstrip.webcodecs.internal.render.transitionMixAt
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldNotBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

internal class TransitionLowering(
  val plan: ResolvedComposition,
  val render: BrowserRender,
)

internal suspend fun transitionLoweringOf(
  composition: Composition,
  infos: Map<MediaSource, MediaInfo>,
  spec: ExportSpec = RATED_SPEC,
  device: DeviceCapabilities = DEVICE,
): TransitionLowering {
  val lowered = BrowserPlanSupport.lower(composition, infos, spec, device)
  return TransitionLowering(lowered.export.composition.shouldNotBeNull(), lowered.graph.shouldNotBeNull())
}

@OptIn(ExperimentalFilmstripApi::class)
class BrowserTransitionPlanTest {
  private val fadeThrough = Transition(TransitionKind.FadeThrough(MAGENTA), WINDOW)
  private val dissolve = Transition(TransitionKind.Dissolve, WINDOW)

  private suspend fun joinOf(
    first: Clip = Clip(SOURCE),
    second: Clip = Clip(FILLER).withTransitionIn(fadeThrough),
  ): TransitionLowering {
    val edit = Composition(listOf(Track(listOf(first, second))), audio = AudioSpec.Remove)
    return transitionLoweringOf(edit, mapOf(SOURCE to infoOf(FRAME), FILLER to infoOf(FRAME)))
  }

  @Test
  fun everyOutputSlotIsDrawnOnce() =
    runTest {
      val lowering = joinOf()

      val drawn =
        (0 until lowering.render.leadFrames).toList() +
          lowering.render.clips.flatMap { clip -> clip.firstSlot until clip.firstSlot + clip.frames + clip.heldFrames }
      drawn shouldBe (0 until lowering.plan.videoSlots).toList()
    }

  @Test
  fun estimatedFramesEqualsTheVideoSlots() =
    runTest {
      val lowering = joinOf()

      lowering.render.estimatedFrames shouldBe lowering.plan.videoSlots
    }

  @Test
  fun aFirstClipFadingInFromTheFillDrawsEverySlotOnce() =
    runTest {
      val lowering = joinOf(first = Clip(SOURCE).withTransitionIn(dissolve), second = Clip(FILLER))

      lowering.render.estimatedFrames shouldBe lowering.plan.videoSlots
      lowering.render.clips
        .first()
        .transitionIn
        .shouldNotBeNull()
    }

  @Test
  fun theBlendedSlotsAreTheOnesTheTransitionNames() =
    runTest {
      val lowering = joinOf()
      val resolved =
        lowering.plan.tracks
          .first()
          .clips

      lowering.render.clips.zip(resolved).forEach { (clip, edge) ->
        clip.transitionIn shouldBe edge.transitionIn
        clip.transitionOut shouldBe edge.transitionOut
      }
      val named = resolved.flatMap { listOfNotNull(it.transitionIn, it.transitionOut) }
      named.isNotEmpty() shouldBe true
      val blended =
        (0 until lowering.plan.videoSlots).filter { slot ->
          lowering.render.clips.any { it.transitionMixAt(lowering.render.slotUs(slot)) != null }
        }
      blended shouldBe named.flatMap { it.slots.toList() }.sorted()
    }

  @Test
  fun aBlendedSlotCarriesTheSharedWeight() =
    runTest {
      val lowering = joinOf()
      val edge =
        lowering.plan.tracks
          .first()
          .clips[1]
          .transitionIn
          .shouldNotBeNull()
      val clip = lowering.render.clips[1]

      edge.slots.forEach { slot ->
        val mix = clip.transitionMixAt(lowering.render.slotUs(slot)).shouldNotBeNull()
        mix.progress shouldBe transitionProgressAt(slot, edge.slots, edge.easing)
        mix.colourIsLater shouldBe false
      }
    }

  @Test
  fun aCopyEligibleClipWithATransitionInLowersAsATranscode() =
    runTest {
      val plain = Composition(listOf(Track(listOf(Clip(SOURCE)))))
      val fading = Composition(listOf(Track(listOf(Clip(SOURCE).withTransitionIn(fadeThrough)))))
      val infos = mapOf(SOURCE to infoOf(FRAME))

      transitionLoweringOf(plain, infos, ExportSpec()).plan.path shouldBe ExportPath.Copy
      val lowering = transitionLoweringOf(fading, infos, ExportSpec())

      lowering.plan.path shouldBe ExportPath.Transcode
      lowering.render.videoEncoding.shouldNotBeNull()
    }

  @Test
  fun aKeptHdrGradeWithAFadeThroughIsRefusedWithTheHdrAnswer() =
    runTest {
      val edit =
        Composition(listOf(Track(listOf(Clip(SOURCE).withTransitionIn(fadeThrough)))), audio = AudioSpec.Remove)
      val infos = mapOf(SOURCE to infoOf(FRAME, HdrTransfer.Pq))

      val refused = BrowserPlanSupport.lower(edit, infos, HDR_SPEC, HDR_DEVICE).verdict
      val reasons = refused.shouldBeInstanceOf<Verdict.Incapable>().reasons.map { it.message }

      reasons shouldContain TRANSITION_HDR_PENDING
      val toneMapped =
        BrowserPlanSupport.lower(edit, infos, ExportSpec(hdr = HdrMode.ToneMapToSdr), HDR_DEVICE).verdict
      toneMapped.shouldNotBeInstanceOf<Verdict.Incapable>()
    }

  @Test
  fun aTransitionBetweenTwoClipsIsRefusedWithTheUnsupportedAnswer() =
    runTest {
      val edit =
        Composition(
          listOf(Track(listOf(Clip(SOURCE), Clip(FILLER).withTransitionIn(dissolve)))),
          audio = AudioSpec.Remove,
        )
      val infos = mapOf(SOURCE to infoOf(FRAME), FILLER to infoOf(FRAME))

      val reasons =
        BrowserPlanSupport
          .lower(edit, infos)
          .verdict
          .shouldBeInstanceOf<Verdict.Incapable>()
          .reasons

      reasons.map { it.message } shouldContain TRANSITION_UNSUPPORTED
    }

  private companion object {
    val FRAME = Size(1280, 720)
    val WINDOW = 400.milliseconds
    val MAGENTA = ArgbColor(0xFFFF00FF)
  }
}
