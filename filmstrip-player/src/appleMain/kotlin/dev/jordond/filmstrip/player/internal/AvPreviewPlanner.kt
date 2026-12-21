package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.FilmstripComponents
import dev.jordond.filmstrip.avfoundation.avFoundationExportEngine
import dev.jordond.filmstrip.capability.FidelityNote
import dev.jordond.filmstrip.capability.OutputProperty
import dev.jordond.filmstrip.capability.PreviewFidelity
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.effect.PreviewClock
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.PreviewQualityPolicy

internal class AvPreviewPlanner(
  val components: FilmstripComponents,
  private val previewClock: PreviewClock? = null,
) : PreviewPlanner<PreviewPlan> {
  private val engine = avFoundationExportEngine(components)

  override suspend fun plan(
    composition: Composition,
    policy: PreviewQualityPolicy,
    exportSpec: ExportSpec,
  ): PlanResult<PreviewPlan, PlaybackError> =
    planPreview(composition, policy, exportSpec, AV_FIDELITY, engine::exportGrade) { edit, spec, layoutSize, grade ->
      engine.resolve(edit, spec, layoutSize, grade, previewClock)
    }
}

private val AV_FIDELITY: List<FidelityNote> =
  listOf(
    NO_ENCODER_PREVIEW,
    DISPLAY_DECIDES_HDR,
    FidelityNote(
      property = OutputProperty.Smoothness,
      fidelity = PreviewFidelity.Approximate,
      message = "A preview frame Core Image could not render in time is dropped. An exported one is not.",
    ),
  )
