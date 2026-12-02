package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.capability.FidelityNote
import dev.jordond.filmstrip.capability.ParityNote
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.InertNotice
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.geometry.effectiveHeight
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.PreviewInfo
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.transform.internal.ExportGrade
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr

internal typealias CompositionResolve = suspend (Composition, ExportSpec, Size?, ResolvedHdr?) -> ResolveResult

internal typealias CompositionGrade = suspend (Composition, ExportSpec) -> ExportGrade

internal fun cappedHeight(
  heightPx: Int?,
  naturalHeight: Int,
): Int? = effectiveHeight(heightPx?.takeIf { it > 0 }, naturalHeight, framedByStill = false)

internal fun PreviewQualityPolicy.cappedHeight(naturalHeight: Int): Int? = cappedHeight(heightCap, naturalHeight)

private val PreviewQualityPolicy.heightCap: Int?
  get() =
    when (this) {
      PreviewQualityPolicy.Full -> null
      is PreviewQualityPolicy.CapHeight -> heightPx
    }

internal class HeightLowering(
  val resolved: ResolvedComposition,
  val verdict: Verdict,
  val naturalSize: Size,
  val spec: ExportSpec,
  val layoutSize: Size?,
)

internal suspend fun lowerAtHeight(
  composition: Composition,
  heightPx: Int?,
  exportSpec: ExportSpec,
  grade: CompositionGrade,
  resolve: CompositionResolve,
): PlanResult<HeightLowering, FilmstripError> {
  val hdr =
    when (val settled = grade(composition, exportSpec)) {
      is ExportGrade.Refused -> return PlanResult.Refused(settled.error)
      is ExportGrade.Settled -> settled.hdr
    }
  val natural =
    when (val result = resolve(composition, ExportSpec(), null, hdr)) {
      is ResolveResult.Refused -> return PlanResult.Refused(result.error)
      is ResolveResult.Resolved -> result
    }

  val naturalSize = natural.composition.output.size
  val cap =
    cappedHeight(heightPx, naturalSize.height)
      ?: return PlanResult.Ready(HeightLowering(natural.composition, natural.verdict, naturalSize, ExportSpec(), null))

  val spec = ExportSpec(heightPx = cap)
  return when (val result = resolve(composition, spec, naturalSize, hdr)) {
    is ResolveResult.Refused -> {
      PlanResult.Refused(result.error)
    }
    is ResolveResult.Resolved -> {
      PlanResult.Ready(
        HeightLowering(result.composition, result.verdict, naturalSize, spec, naturalSize),
      )
    }
  }
}

internal class PreviewPlan(
  override val resolved: ResolvedComposition,
  override val info: PreviewInfo,
  val spec: ExportSpec,
  val layoutSize: Size?,
) : PlannedPreview

internal suspend fun planPreview(
  composition: Composition,
  policy: PreviewQualityPolicy,
  exportSpec: ExportSpec,
  fidelity: List<FidelityNote>,
  grade: CompositionGrade,
  sdrOnlySurface: Boolean = false,
  resolve: CompositionResolve,
): PlanResult<PreviewPlan, PlaybackError> {
  val asked =
    when (val result = lowerAtHeight(composition, policy.heightCap, exportSpec, grade, resolve)) {
      is PlanResult.Refused -> return PlanResult.Refused(result.error.toPlaybackError())
      is PlanResult.Ready -> result.plan
    }
  val mapsForSurface =
    sdrOnlySurface && asked.resolved.hdr == ResolvedHdr.Keep && asked.resolved.hdrTransfer != null
  val lowering =
    if (!mapsForSurface) {
      asked
    } else {
      val mapped: CompositionGrade = { _, _ -> ExportGrade.Settled(ResolvedHdr.ToneMap) }
      when (val result = lowerAtHeight(composition, policy.heightCap, exportSpec, mapped, resolve)) {
        is PlanResult.Refused -> return PlanResult.Refused(result.error.toPlaybackError())
        is PlanResult.Ready -> result.plan
      }
    }

  return PlanResult.Ready(
    PreviewPlan(
      resolved = lowering.resolved,
      info =
        PreviewInfo(
          outputSize = lowering.naturalSize,
          renderScale =
            lowering.resolved.output.size.height
              .toFloat() / lowering.naturalSize.height,
          parity = lowering.verdict.parity(),
          parityNotes = lowering.verdict.parityNotes(),
          fidelity =
            when {
              lowering.resolved.hdr != ResolvedHdr.ToneMap -> fidelity
              mapsForSurface -> fidelity - DISPLAY_DECIDES_HDR + SDR_SURFACE_MAPS_HDR
              else -> fidelity - DISPLAY_DECIDES_HDR
            },
          inertNotices = lowering.verdict.inertNotices(),
        ),
      spec = lowering.spec,
      layoutSize = lowering.layoutSize,
    ),
  )
}

internal fun Verdict.parity(): EffectParity = plan()?.parity ?: EffectParity.Exact

internal fun Verdict.parityNotes(): List<ParityNote> = plan()?.effectOrder?.mapNotNull { it.note }.orEmpty()

internal fun Verdict.inertNotices(): List<InertNotice> = plan()?.inertNotices.orEmpty()

private fun Verdict.plan(): ExportPlan? =
  when (this) {
    is Verdict.Runnable -> plan
    is Verdict.Incapable -> withoutUnsupported?.plan
  }

internal fun FilmstripError.toPlaybackError(): PlaybackError =
  when (val arm = this) {
    is FilmstripError.SourceUnreadable -> {
      PlaybackError.SourceUnreadable(message)
    }
    is FilmstripError.SourceNotExportable -> {
      PlaybackError.SourceNotExportable(message)
    }
    is FilmstripError.BackendMissing -> {
      PlaybackError.BackendMissing(arm.artifact, message)
    }
    is FilmstripError.VersionMismatch -> {
      val error = arm
      PlaybackError.VersionMismatch(error.artifact, error.artifactVersion, error.coreVersion, message)
    }
    is FilmstripError.ContextMissing -> {
      PlaybackError.ContextMissing(message)
    }
    is FilmstripError.ToolchainMissing -> {
      PlaybackError.ToolchainMissing(arm.tool, arm.foundVersion, message)
    }
    is FilmstripError.NoEncoder,
    is FilmstripError.UnsupportedResolution,
    is FilmstripError.DecoderRejectedInput,
    is FilmstripError.InvalidComposition,
    is FilmstripError.UnsupportedEffect,
    is FilmstripError.UnpreviewableEffect,
    is FilmstripError.PlatformEffectAsymmetry,
    is FilmstripError.UnsupportedStillFormat,
    is FilmstripError.UnsupportedContainer,
    -> {
      PlaybackError.UnsupportedFormat(message)
    }
    is FilmstripError.Underlying -> {
      PlaybackError.Underlying(arm.platformCode, message)
    }
    is FilmstripError.InterruptedByBackgrounding,
    is FilmstripError.InsufficientStorage,
    is FilmstripError.SinkUnwritable,
    is FilmstripError.TimedOut,
    is FilmstripError.OverlayBakeFailed,
    -> {
      PlaybackError.Underlying(null, message)
    }
  }
