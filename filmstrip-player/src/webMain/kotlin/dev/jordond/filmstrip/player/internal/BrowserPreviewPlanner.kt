package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.FilmstripComponents
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.capability.FidelityNote
import dev.jordond.filmstrip.capability.OutputProperty
import dev.jordond.filmstrip.capability.PreviewFidelity
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.effect.PreviewClock
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.PreviewInfo
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.webcodecs.internal.preview.browserCanDecodeAudio
import dev.jordond.filmstrip.webcodecs.internal.preview.browserCanDecodeVideo
import dev.jordond.filmstrip.webcodecs.webCodecsExportEngine

internal class BrowserPreviewPlan(
  val edit: Composition,
  override val resolved: ResolvedComposition,
  override val info: PreviewInfo,
) : PlannedPreview

internal open class BrowserPreviewPlanner(
  val components: FilmstripComponents,
  readDevice: (suspend () -> DeviceCapabilities)? = null,
  private val previewClock: PreviewClock? = null,
) : PreviewPlanner<BrowserPreviewPlan> {
  private val engine = webCodecsExportEngine(components, readDevice = readDevice)

  override suspend fun plan(
    composition: Composition,
    policy: PreviewQualityPolicy,
    exportSpec: ExportSpec,
  ): PlanResult<BrowserPreviewPlan, PlaybackError> {
    val missingDecoder =
      when {
        composition.audio == AudioSpec.AudioOnly -> NO_AUDIO_DECODER.takeUnless { browserCanDecodeAudio() }
        else -> NO_VIDEO_DECODER.takeUnless { browserCanDecodeVideo() }
      }
    missingDecoder?.let { return PlanResult.Refused(PlaybackError.DecoderUnavailable(it)) }
    return when (
      val result =
        planPreview(
          composition,
          policy,
          exportSpec,
          emptyList(),
          engine::exportGrade,
        ) { edit, spec, layoutSize, grade -> engine.resolve(edit, spec, layoutSize, grade, previewClock) }
    ) {
      is PlanResult.Refused -> {
        result
      }
      is PlanResult.Ready -> {
        val resolved = result.plan.resolved
        val info = result.plan.info
        val fidelity = browserFidelity(resolved.hdr)
        PlanResult.Ready(
          BrowserPreviewPlan(
            composition,
            resolved,
            PreviewInfo(info.outputSize, info.renderScale, info.parity, info.parityNotes, fidelity, info.inertNotices),
          ),
        )
      }
    }
  }
}

internal fun browserFidelity(hdr: ResolvedHdr): List<FidelityNote> =
  listOf(
    NO_ENCODER_PREVIEW,
    when (hdr) {
      ResolvedHdr.Keep -> KEPT_GRADE
      ResolvedHdr.ToneMap -> TONE_MAPPED
    },
    FidelityNote(
      property = OutputProperty.Smoothness,
      fidelity = PreviewFidelity.Approximate,
      message = "A frame the decoder could not deliver in time is held. An exported one is not.",
    ),
  )

internal const val NO_VIDEO_DECODER = "This browser has no WebCodecs video decoder, so it can't preview video."

internal const val NO_AUDIO_DECODER = "This browser has no WebCodecs audio decoder, so it can't preview audio."

private val KEPT_GRADE =
  FidelityNote(
    property = OutputProperty.HdrAppearance,
    fidelity = PreviewFidelity.NotPreviewable,
    message = "The canvas composites in standard range, so an HDR grade is not what the preview shows.",
  )

private val TONE_MAPPED =
  FidelityNote(
    property = OutputProperty.HdrAppearance,
    fidelity = PreviewFidelity.Exact,
    message = "The preview runs the tone curve the export does, so the SDR frame it shows is the one the file holds.",
  )
