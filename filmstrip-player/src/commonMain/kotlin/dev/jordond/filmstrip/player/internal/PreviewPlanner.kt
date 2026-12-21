package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.capability.FidelityNote
import dev.jordond.filmstrip.capability.OutputProperty
import dev.jordond.filmstrip.capability.PreviewFidelity
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.PreviewInfo
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition

internal interface PlannedPreview {
  val resolved: ResolvedComposition

  val info: PreviewInfo
}

internal interface PreviewPlanner<out P : PlannedPreview> {
  suspend fun plan(
    composition: Composition,
    policy: PreviewQualityPolicy,
    exportSpec: ExportSpec,
  ): PlanResult<P, PlaybackError>
}

internal val NO_ENCODER_PREVIEW: FidelityNote =
  FidelityNote(
    property = OutputProperty.EncoderArtifacts,
    fidelity = PreviewFidelity.NotPreviewable,
    message = "The preview never runs an encoder, so banding and blocking only appear in an export.",
  )

internal val DISPLAY_DECIDES_HDR: FidelityNote =
  FidelityNote(
    property = OutputProperty.HdrAppearance,
    fidelity = PreviewFidelity.NotPreviewable,
    message = "How an HDR grade looks is decided by the display, not by the composition.",
  )

internal val SDR_SURFACE_MAPS_HDR: FidelityNote =
  FidelityNote(
    property = OutputProperty.HdrAppearance,
    fidelity = PreviewFidelity.NotPreviewable,
    message = "This preview surface shows SDR only, so the preview tone maps an HDR grade the export keeps.",
  )
