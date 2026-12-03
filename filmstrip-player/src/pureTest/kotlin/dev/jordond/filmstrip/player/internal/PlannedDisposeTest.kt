package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.player.SetCompositionRequest
import dev.jordond.filmstrip.player.SetCompositionResult
import dev.jordond.filmstrip.player.internal.PlanFixtures.EDIT
import dev.jordond.filmstrip.player.internal.PlanFixtures.OTHER_EDIT
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlin.test.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlannedDisposeTest {
  private val scope = TestScope()
  private val planner = RecordingPlanner()
  private val engine = PlanRecordingEngine(scope, planner)

  @Test
  fun `a new edit after dispose is superseded at once`() {
    load(EDIT)
    engine.dispose()

    load(OTHER_EDIT) shouldBe listOf(SetCompositionResult.Superseded)
    planner.asked shouldBe listOf(EDIT to PreviewQualityPolicy.Full)
  }

  @Test
  fun `an equal edit after dispose is superseded at once`() {
    load(EDIT)
    engine.graphStanding = true
    engine.dispose()

    load(EDIT) shouldBe listOf(SetCompositionResult.Superseded)
  }

  private fun load(composition: Composition): List<SetCompositionResult> {
    val results = mutableListOf<SetCompositionResult>()
    engine.setComposition(SetCompositionRequest(composition)) { results += it }
    scope.runCurrent()
    return results
  }
}
