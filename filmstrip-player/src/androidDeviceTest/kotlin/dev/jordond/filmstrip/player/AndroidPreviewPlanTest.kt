package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media3.internal.bounds.readClips
import dev.jordond.filmstrip.media3.internal.preview.Media3Span
import dev.jordond.filmstrip.media3.internal.preview.toMedia3Preview
import dev.jordond.filmstrip.player.internal.Media3PreviewPlan
import dev.jordond.filmstrip.player.internal.Media3PreviewPlanner
import dev.jordond.filmstrip.player.internal.PlanResult
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class AndroidPreviewPlanTest {
  @Test
  fun aClipOpeningInsideASourceFrameIsLaidTheWayTheExportLaysIt() =
    runTest(timeout = TIMEOUT) {
      withContext(Dispatchers.Default) {
        val planned =
          Media3PreviewPlanner(
            CONTRACT_COMPONENTS,
          ).plan(openingInsideAFrame(), PreviewQualityPolicy.Full, ExportSpec())
        val plan = planned.shouldBeInstanceOf<PlanResult.Ready<Media3PreviewPlan>>().plan

        val preview = plan.resolved.toMedia3Preview(plan.bounds)
        val exported = plan.resolved.toMedia3Preview(plan.resolved.readClips())

        withClue("the export shows no frame of its own, so the case proves nothing") {
          exported.spans
            .first()
            .shown
            .shouldNotBeEmpty()
        }
        preview.spans.map { it.laid() } shouldBe exported.spans.map { it.laid() }
      }
    }

  private fun Media3Span.laid(): Triple<Long, Long, List<Pair<Duration, Duration>>> =
    Triple(item.clippingConfiguration.startPositionUs, item.clippingConfiguration.endPositionUs, shown)

  private fun openingInsideAFrame(): Composition =
    Composition(
      tracks =
        listOf(
          Track(
            listOf(
              Clip(androidFixtureClip(), TimeRange.of(HALF_A_FRAME, HALF_A_FRAME + 1.seconds)),
              Clip(androidFixtureClip(), TimeRange.of(Duration.ZERO, CLIP_LENGTH)),
            ),
          ),
        ),
    )

  private companion object {
    val HALF_A_FRAME: Duration = FIXTURE_FRAME_STEP / 2
    val TIMEOUT: Duration = 1.minutes
  }
}
