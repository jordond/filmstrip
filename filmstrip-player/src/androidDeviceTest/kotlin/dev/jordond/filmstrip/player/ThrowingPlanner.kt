package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.player.internal.Media3PreviewPlan
import dev.jordond.filmstrip.player.internal.Media3PreviewPlanner
import dev.jordond.filmstrip.player.internal.PlanResult

internal class ThrowingPlanner : Media3PreviewPlanner(CONTRACT_COMPONENTS, routes = contractRoutes()) {
  override suspend fun plan(
    composition: Composition,
    policy: PreviewQualityPolicy,
    exportSpec: ExportSpec,
  ): PlanResult<Media3PreviewPlan, PlaybackError> = throw IllegalStateException(REASON)

  private companion object {
    const val REASON = "the device ran out of decoders while the plan was being resolved"
  }
}
