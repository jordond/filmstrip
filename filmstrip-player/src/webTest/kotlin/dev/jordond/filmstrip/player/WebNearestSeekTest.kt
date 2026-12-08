package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.contract.asTestFrame
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitFrame
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.BrowserPreviewPlan
import dev.jordond.filmstrip.player.internal.BrowserPreviewPlanner
import dev.jordond.filmstrip.player.internal.NEAREST_KEY_READ_DEADLINE
import dev.jordond.filmstrip.player.internal.PlanResult
import dev.jordond.filmstrip.player.internal.nearestSeekLanding
import dev.jordond.filmstrip.player.internal.seekLandingOf
import dev.jordond.filmstrip.test.assertFramesSimilar
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import dev.jordond.filmstrip.webcodecs.internal.preview.toBrowserPreview
import dev.jordond.filmstrip.webcodecs.webCodecsExportEngine
import io.kotest.assertions.withClue
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.awaitCancellation
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class WebNearestSeekTest {
  @Test
  fun `a relaxed seek lands where the shared rule does on keys the browser read`() =
    landsWhereTheSharedRuleDoes(webFixtureComposition(), TARGETS.associateWith { null })

  @Test
  fun `a relaxed seek in a trimmed clip at speed two lands on the key's slot in the clip's own time`() =
    landsWhereTheSharedRuleDoes(
      Composition(
        listOf(
          Track(
            listOf(
              Clip(
                webFixtureSource(),
                TimeRange.of(250.milliseconds, 1450.milliseconds),
                speed = ClipSpeed.Constant(2.0),
              ),
            ),
          ),
        ),
        audio = AudioSpec.Remove,
      ),
      mapOf(205.milliseconds to true, 330.milliseconds to true, 60.milliseconds to true),
    )

  @Test
  fun `a relaxed seek beside a transition window snaps outside it and lands exactly inside it`() =
    landsWhereTheSharedRuleDoes(
      Composition(
        listOf(
          Track(
            listOf(
              Clip(webFixtureSource(), TimeRange.of(Duration.ZERO, CLIP_LENGTH)),
              Clip(webFixtureSource(), TimeRange.of(Duration.ZERO, CLIP_LENGTH))
                .withTransitionIn(Transition(TransitionKind.Dissolve, WINDOW)),
            ),
          ),
        ),
        audio = AudioSpec.Remove,
      ),
      mapOf(1650.milliseconds to true, 1300.milliseconds to false),
    )

  @Test
  fun `a key read that never answers lands exactly once the deadline passes`() =
    contractTest { scope ->
      val composition = webFixtureComposition()
      val resolved = planned(composition)
      val engine =
        WebEngineUnderTest(
          scope,
          readNeighbours = { _, _, _ -> awaitCancellation() },
          keyReadDeadline = NEAREST_KEY_READ_DEADLINE,
        ).engine
      withEngine(engine) { recorder ->
        engine.awaitComposition(composition).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }
        val target = FIXTURE_SYNC_INTERVAL + 100.milliseconds

        engine.seekTo(target, SeekAccuracy.Nearest)
        awaitContract("the relaxed seek to complete past the deadline") { recorder.seekCompletions.isNotEmpty() }

        recorder.seekCompletions.last().position shouldBe resolved.seekLandingOf(target)
      }
    }

  @Test
  fun `a relaxed seek across a slower source behind an opening clip lands where the shared rule does`() =
    landsWhereTheSharedRuleDoes(
      { slowerBehindAnOpening() },
      (LEAD.inWholeMilliseconds..SLOWER_END.inWholeMilliseconds step SLOWER_STEP_MS)
        .associate { it.milliseconds to null },
    )

  private suspend fun slowerBehindAnOpening(): Composition =
    Composition(
      listOf(
        Track(
          listOf(
            Clip(webFixtureSource(), TimeRange.of(Duration.ZERO, LEAD)),
            Clip(WebShortClips.sourceAt(FrameRate.of(SLOWER_RATE))),
          ),
        ),
      ),
      audio = AudioSpec.Remove,
    )

  private fun landsWhereTheSharedRuleDoes(
    composition: Composition,
    targets: Map<Duration, Boolean?>,
  ) = landsWhereTheSharedRuleDoes({ composition }, targets)

  private fun landsWhereTheSharedRuleDoes(
    build: suspend () -> Composition,
    targets: Map<Duration, Boolean?>,
  ) = contractTest { scope ->
    val composition = build()
    val resolved = planned(composition)
    val preview = resolved.toBrowserPreview(composition)
    val engine = WebEngineUnderTest(scope).engine
    try {
      withEngine(engine) { recorder ->
        engine.awaitComposition(composition).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the engine to become seekable") { recorder.lastState.hasComposition }

        for ((target, snaps) in targets) {
          val expected =
            resolved.nearestSeekLanding(
              target,
              Duration.INFINITE,
            ) { source, ask -> preview.syncNeighbours(source, ask) }
          snaps?.let { withClue("a relaxed seek to $target snaps to a key") { expected.onKey shouldBe it } }
          val seeks = recorder.seekCompletions.size
          engine.seekTo(target, SeekAccuracy.Nearest)
          awaitContract("the relaxed seek to $target to complete") { recorder.seekCompletions.size > seeks }
          val landed = recorder.seekCompletions.last().position
          withClue("a relaxed seek to $target") { landed shouldBe expected.time }

          val shown = engine.readback.awaitFrame(landed)
          val exacts = recorder.seekCompletions.size
          engine.seekTo(expected.time, SeekAccuracy.Exact)
          awaitContract("the exact seek to ${expected.time} to complete") { recorder.seekCompletions.size > exacts }
          assertFramesSimilar(
            expected = engine.readback.awaitFrame(expected.time).asTestFrame(),
            actual = shown.asTestFrame(),
            message = "the relaxed seek to $target and an exact seek to ${expected.time}",
          )
        }
      }
    } finally {
      preview.release()
    }
  }

  @Test
  fun `a key off the slot grid lands on the first slot at or after it`() =
    contractTest { _ ->
      val composition = webFixtureComposition()
      val resolved = resolvedAtNtsc(composition)
      val preview = resolved.toBrowserPreview(composition)
      try {
        val landing =
          resolved
            .nearestSeekLanding(
              OFF_GRID_TARGET,
              Duration.INFINITE,
            ) { source, ask -> preview.syncNeighbours(source, ask) }
            .time
        val clip =
          resolved.tracks
            .first()
            .clips
            .first()
        val slot = outputSlotOf(landing, NTSC)

        resolved.output.frameRate shouldBe NTSC
        landing shouldNotBe resolved.seekLandingOf(OFF_GRID_TARGET)
        sourceTimeOfSlot(
          clip.start,
          clip.span.start,
          clip.speed,
          slot,
          NTSC,
          clip.runStart,
        ) shouldBeGreaterThanOrEqualTo
          FIXTURE_SYNC_INTERVAL
        sourceTimeOfSlot(
          clip.start,
          clip.span.start,
          clip.speed,
          slot - 1,
          NTSC,
          clip.runStart,
        ) shouldBeLessThan
          FIXTURE_SYNC_INTERVAL
        outputSlotTime(slot, NTSC) shouldBe landing
      } finally {
        preview.release()
      }
    }

  private suspend fun planned(composition: Composition): ResolvedComposition {
    val result = BrowserPreviewPlanner(CONTRACT_COMPONENTS).plan(composition, PreviewQualityPolicy.Full, ExportSpec())
    return result.shouldBeInstanceOf<PlanResult.Ready<BrowserPreviewPlan>>().plan.resolved
  }

  private suspend fun resolvedAtNtsc(composition: Composition): ResolvedComposition =
    webCodecsExportEngine(CONTRACT_COMPONENTS)
      .resolve(composition, ExportSpec(videoCodec = VideoCodec.H264, frameRate = NTSC))
      .shouldBeInstanceOf<ResolveResult.Resolved>()
      .composition

  private companion object {
    val NTSC: FrameRate = FrameRate.ntsc(30)
    val OFF_GRID_TARGET: Duration = FIXTURE_SYNC_INTERVAL + 200.milliseconds
    val WINDOW: Duration = 300.milliseconds
    const val SLOWER_RATE = 24
    val LEAD: Duration = 500.milliseconds
    val SLOWER_END: Duration = 1_900.milliseconds
    const val SLOWER_STEP_MS = 60L
    val TARGETS: List<Duration> =
      listOf(400.milliseconds, 700.milliseconds, 1200.milliseconds, 1300.milliseconds)
  }
}
