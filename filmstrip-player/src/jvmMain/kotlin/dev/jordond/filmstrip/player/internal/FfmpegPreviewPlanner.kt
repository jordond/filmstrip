package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.FilmstripComponents
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.capability.FidelityNote
import dev.jordond.filmstrip.capability.OutputProperty
import dev.jordond.filmstrip.capability.PreviewFidelity
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewStreamResult
import dev.jordond.filmstrip.ffmpeg.internal.preview.hasPreviewAudio
import dev.jordond.filmstrip.ffmpeg.internal.preview.openPreview
import dev.jordond.filmstrip.ffmpeg.internal.preview.openPreviewCodes
import dev.jordond.filmstrip.ffmpeg.internal.preview.syncNeighbours
import dev.jordond.filmstrip.ffmpeg.registeredFfmpegEngine
import dev.jordond.filmstrip.internal.period
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.PreviewInfo
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.transform.internal.KeyAsk
import dev.jordond.filmstrip.transform.internal.SyncNeighbours
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import kotlin.time.Duration

internal open class FfmpegPreviewPlanner(
  val components: FilmstripComponents,
) : PreviewPlanner<PreviewPlan> {
  private val engine = components.registeredFfmpegEngine()

  final override suspend fun plan(
    composition: Composition,
    policy: PreviewQualityPolicy,
    exportSpec: ExportSpec,
  ): PlanResult<PreviewPlan, PlaybackError> {
    val engine = engine ?: return PlanResult.Refused(MISSING_FFMPEG.toPlaybackError())
    return when (
      val result =
        planPreview(
          composition,
          policy,
          exportSpec,
          emptyList(),
          engine::exportGrade,
          resolve = engine::resolve,
        )
    ) {
      is PlanResult.Refused -> {
        result
      }
      is PlanResult.Ready -> {
        val plan = result.plan
        val info = plan.info
        val fidelity = ffmpegFidelity(plan.resolved.hdr)
        PlanResult.Ready(
          PreviewPlan(
            plan.resolved,
            PreviewInfo(info.outputSize, info.renderScale, info.parity, info.parityNotes, fidelity, info.inertNotices),
            plan.spec,
            plan.layoutSize,
          ),
        )
      }
    }
  }

  open suspend fun open(
    plan: PreviewPlan,
    composition: Composition,
    at: Duration,
  ): PreviewStreamResult =
    engine?.openPreview(composition, plan.spec, plan.layoutSize, at, plan.resolved.hdr)
      ?: PreviewStreamResult.Refused(MISSING_FFMPEG)

  open suspend fun openWithAudio(
    plan: PreviewPlan,
    composition: Composition,
    at: Duration,
  ): PreviewStreamResult =
    engine?.openPreview(composition, plan.spec, plan.layoutSize, at, plan.resolved.hdr, audio = true)
      ?: PreviewStreamResult.Refused(MISSING_FFMPEG)

  open suspend fun hasPreviewAudio(): Boolean = engine?.hasPreviewAudio() == true

  open suspend fun syncNeighbours(
    source: MediaSource,
    ask: KeyAsk,
  ): SyncNeighbours? = readKeys(source, ask)

  open suspend fun readKeys(
    source: MediaSource,
    ask: KeyAsk,
  ): SyncNeighbours? = engine?.syncNeighbours(source, ask)

  open suspend fun openCodes(
    plan: PreviewPlan,
    composition: Composition,
    at: Duration,
  ): PreviewStreamResult =
    engine?.openPreviewCodes(composition, plan.spec, plan.layoutSize, at, plan.resolved.hdr)
      ?: PreviewStreamResult.Refused(MISSING_FFMPEG)
}

internal val MISSING_FFMPEG: FilmstripError.BackendMissing =
  FilmstripError.BackendMissing(
    artifact = FFMPEG_ARTIFACT,
    message =
      "The desktop preview runs on ffmpeg. Add $FFMPEG_ARTIFACT and register it with " +
        "Filmstrip { ffmpegBackend() }.",
  )

private const val FFMPEG_ARTIFACT = "dev.jordond.filmstrip:filmstrip-transform-ffmpeg"

internal fun ffmpegFidelity(hdr: ResolvedHdr): List<FidelityNote> =
  listOf(
    NO_ENCODER_PREVIEW,
    when (hdr) {
      ResolvedHdr.Keep -> KEPT_GRADE
      ResolvedHdr.ToneMap -> TONE_MAPPED
    },
    FidelityNote(
      property = OutputProperty.Smoothness,
      fidelity = PreviewFidelity.Approximate,
      message = "Frames are paced as the decoder delivers them, and one that arrives late is late here only.",
    ),
  )

private val KEPT_GRADE =
  FidelityNote(
    property = OutputProperty.HdrAppearance,
    fidelity = PreviewFidelity.NotPreviewable,
    message = "The pump converts a grade straight to RGB, so an HDR export looks nothing like this.",
  )

private val TONE_MAPPED =
  FidelityNote(
    property = OutputProperty.HdrAppearance,
    fidelity = PreviewFidelity.Exact,
    message = "The pump runs the tone curve the export does, so the SDR frame it shows is the one the file holds.",
  )

internal val PreviewPlan.frameStep: Duration get() = resolved.frameStep

internal val PreviewPlan.frameRate: FrameRate get() = resolved.frameRate

internal val ResolvedComposition.frameStep: Duration
  get() = frameRate.period
