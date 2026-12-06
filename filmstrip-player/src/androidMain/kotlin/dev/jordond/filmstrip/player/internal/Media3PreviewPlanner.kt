package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.FilmstripComponents
import dev.jordond.filmstrip.capability.FidelityNote
import dev.jordond.filmstrip.capability.OutputProperty
import dev.jordond.filmstrip.capability.PreviewFidelity
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.effect.PreviewClock
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media3.internal.bounds.Media3ClipReads
import dev.jordond.filmstrip.media3.internal.bounds.readClips
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.media3.media3ExportEngine
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.PreviewInfo
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import kotlin.concurrent.Volatile

internal class Media3PreviewPlan(
  override val resolved: ResolvedComposition,
  override val info: PreviewInfo,
  val bounds: Media3ClipReads,
) : PlannedPreview

internal open class Media3PreviewPlanner(
  val components: FilmstripComponents,
  private val previewClock: PreviewClock? = null,
  drawsYuvTarget: (() -> Boolean?)? = null,
  val routes: Media3RoutePicker,
) : PreviewPlanner<Media3PreviewPlan> {
  private val engine =
    drawsYuvTarget?.let { media3ExportEngine(components, drawsYuvTarget = it, routes = routes) }
      ?: media3ExportEngine(components, routes = routes)

  @Volatile
  var sdrOnlySurface: Boolean = false

  override suspend fun plan(
    composition: Composition,
    policy: PreviewQualityPolicy,
    exportSpec: ExportSpec,
  ): PlanResult<Media3PreviewPlan, PlaybackError> =
    when (
      val result =
        planPreview(
          composition,
          policy,
          exportSpec,
          MEDIA3_FIDELITY,
          engine::exportGrade,
          sdrOnlySurface,
        ) { edit, spec, layoutSize, grade -> engine.resolve(edit, spec, layoutSize, grade, previewClock) }
    ) {
      is PlanResult.Refused -> {
        result
      }
      is PlanResult.Ready -> {
        val plan = result.plan
        PlanResult.Ready(Media3PreviewPlan(plan.resolved, plan.info, plan.resolved.readClips()))
      }
    }
}

private val MEDIA3_FIDELITY: List<FidelityNote> =
  listOf(
    NO_ENCODER_PREVIEW,
    DISPLAY_DECIDES_HDR,
    FidelityNote(
      property = OutputProperty.Smoothness,
      fidelity = PreviewFidelity.Approximate,
      message = "A preview frame the graph could not render in time is dropped. An exported one is not.",
    ),
  )
