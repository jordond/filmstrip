package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.diagnostics.reportExportFailure
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSink
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlin.coroutines.cancellation.CancellationException

/**
 * Plans [composition] with the overlays [overlays] bakes drawn over it. Unlike the plan that takes no overlays this
 * draws and encodes pictures, so it is not cheap, and the stage that draws the overlays has to be on screen.
 *
 * The composition is planned once to learn the output frame, the overlays are baked for that frame, and the
 * composition is planned again with them added after its own effects. The second verdict is the one returned, and
 * the first verdict comes back when the bake gives no overlays.
 *
 * A first plan that is [Verdict.Incapable] is baked for the frame of its [Verdict.Incapable.withoutUnsupported], so the
 * second verdict's fallback carries the overlays too. With no fallback nothing is baked and the first verdict comes
 * back as it is.
 *
 * A bake that cannot run is a [Verdict.Incapable] with no fallback, whose reasons are the first plan's followed by a
 * [FilmstripError.OverlayBakeFailed] saying why.
 *
 * The plan this returns carries the baked pictures, so it exports the same once the stage is gone. It does not follow
 * the stage after that, and an element changed later needs a new plan.
 *
 * ```
 * when (val verdict = filmstrip.plan(composition, spec, overlays)) {
 *   is Verdict.Capable -> filmstrip.export(verdict.plan, sink)
 *   is Verdict.Degraded -> filmstrip.export(verdict.plan, sink)
 *   is Verdict.Incapable -> show(verdict.reasons)
 * }
 * ```
 *
 * @param composition The edit to resolve.
 * @param spec The output being asked for.
 * @param overlays What bakes the overlays, which is the stage's `ComposedOverlayState` in an app.
 * @return What this device will do with the edit and its overlays.
 */
public suspend fun Filmstrip.plan(
  composition: Composition,
  spec: ExportSpec,
  overlays: OverlayBaker,
): Verdict {
  val first = plan(composition, spec)
  val plan =
    when (first) {
      is Verdict.Capable -> first.plan
      is Verdict.Degraded -> first.plan
      is Verdict.Incapable -> first.withoutUnsupported?.plan ?: return first
    }
  val baked = overlays.bakedFor(plan.output.size)
  val refusal = baked.refusal()
  if (refusal != null) {
    val before = (first as? Verdict.Incapable)?.reasons.orEmpty()
    return Verdict.Incapable(before + refusal, withoutUnsupported = null)
  }
  val pictures = baked.getOrThrow()
  return if (pictures.isEmpty()) first else plan(composition.withEffects(composition.effects + pictures), spec)
}

/**
 * Plans and exports [composition] in one call, with the overlays [overlays] bakes drawn over it. The bake draws and
 * encodes pictures, so the stage that draws the overlays has to be on screen when the flow is collected.
 *
 * Nothing happens until the flow is collected. The composition is then planned to learn the output frame, the
 * overlays are baked for that frame, and the composition is exported with them added after its own effects, the way
 * the export that takes no overlays runs it. The bake comes before any wait for another export to finish, so a
 * queued export carries the stage as it was when the flow was collected. The edit may be planned twice.
 *
 * A device that cannot run the edit fails with every reason the plan gives and bakes nothing. A bake that cannot
 * run ends the flow in an [ExportStatus.Failure] carrying a [FilmstripError.OverlayBakeFailed], and no fallback
 * without the overlays is tried.
 *
 * ```
 * filmstrip.export(composition, spec, sink, overlays).collect { status -> show(status) }
 * ```
 *
 * @param composition The edit to export.
 * @param spec The output being asked for.
 * @param to Where to write the output.
 * @param overlays What bakes the overlays, which is the stage's `ComposedOverlayState` in an app.
 * @return A flow of statuses ending in [ExportStatus.Finished].
 */
public fun Filmstrip.export(
  composition: Composition,
  spec: ExportSpec,
  to: MediaSink,
  overlays: OverlayBaker,
): Flow<ExportStatus> =
  flow {
    val plan =
      when (val first = plan(composition, spec)) {
        is Verdict.Capable -> first.plan
        is Verdict.Degraded -> first.plan
        is Verdict.Incapable -> null
      }
    val baked = if (plan == null) Result.success(emptyList()) else overlays.bakedFor(plan.output.size)
    val refusal = baked.refusal()
    if (refusal != null) {
      reportExportFailure(listOf(refusal), composition)
      emit(ExportStatus.Failure(refusal))
    } else {
      val pictures = baked.getOrThrow()
      emitAll(
        export(
          if (pictures.isEmpty()) composition else composition.withEffects(composition.effects + pictures),
          spec,
          to,
        ),
      )
    }
  }

private suspend fun OverlayBaker.bakedFor(output: Size): Result<List<ImageOverlay>> =
  try {
    Result.success(bake(output))
  } catch (cancelled: CancellationException) {
    throw cancelled
  } catch (failure: Exception) {
    Result.failure(failure)
  }

private fun Result<List<ImageOverlay>>.refusal(): FilmstripError.OverlayBakeFailed? =
  exceptionOrNull()?.let { failure ->
    val reason = (failure as? OverlayBakeException)?.reason ?: FilmstripError.OverlayBakeFailed.Reason.Unknown
    FilmstripError.OverlayBakeFailed(reason, failure.message ?: BAKE_FAILED)
  }

private const val BAKE_FAILED = "The overlays could not be baked."
