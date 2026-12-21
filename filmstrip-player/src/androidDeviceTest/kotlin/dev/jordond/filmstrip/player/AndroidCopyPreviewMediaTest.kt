package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.Media3PreviewPlan
import dev.jordond.filmstrip.player.internal.Media3PreviewPlanner
import dev.jordond.filmstrip.player.internal.PlanResult
import dev.jordond.filmstrip.transform.internal.videoSlots
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class AndroidCopyPreviewMediaTest {
  @Test
  fun anOffGridCopyPlaysForThePlansDuration() =
    contractTest { scope ->
      val edit = offGridCopy()
      val plan =
        Media3PreviewPlanner(CONTRACT_COMPONENTS, routes = contractRoutes())
          .plan(edit, PreviewQualityPolicy.Full, ExportSpec())
          .shouldBeInstanceOf<PlanResult.Ready<Media3PreviewPlan>>()
          .plan
          .resolved
      withClue("an untouched window from the source's start is meant to copy") { plan.path shouldBe ExportPath.Copy }
      withClue("the window was meant to end between two slots") {
        outputSlotTime(plan.videoSlots, plan.output.frameRate) shouldNotBe plan.duration
      }

      val subject = AndroidEngineUnderTest(scope)
      withEngine(subject.engine) {
        subject.engine.awaitComposition(edit).shouldBeInstanceOf<SetCompositionResult.Success>()
        awaitContract("the platform to report a duration of its own") { subject.platformDuration != null }

        subject.platformDuration shouldBe plan.duration
      }
    }

  private fun offGridCopy(): Composition =
    Composition(listOf(Track(listOf(Clip(androidFixtureClip(), TimeRange.of(Duration.ZERO, OFF_GRID_END))))))

  private companion object {
    val OFF_GRID_END = 1_010.milliseconds
  }
}
