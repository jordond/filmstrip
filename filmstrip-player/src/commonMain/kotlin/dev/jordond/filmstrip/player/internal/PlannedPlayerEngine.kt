package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.CompositionDiff
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.diff
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.failureDetail
import dev.jordond.filmstrip.internal.period
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.player.SetCompositionCallback
import dev.jordond.filmstrip.player.SetCompositionRequest
import dev.jordond.filmstrip.player.SetCompositionResult
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.laysLike
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration

internal abstract class PlannedPlayerEngine<P : PlannedPreview>(
  parent: CoroutineScope,
  qualityPolicy: PreviewQualityPolicy,
  exportSpec: ExportSpec,
  private val planner: PreviewPlanner<P>,
) : BasePlayerEngine(parent) {
  protected var loaded: Composition? = null

  protected var plan: P? = null

  protected var policy: PreviewQualityPolicy = qualityPolicy
    private set

  private var exportSpec: ExportSpec = exportSpec

  private val wanted: PlanInputs get() = PlanInputs(policy, exportSpec, planBasis)

  protected open val planBasis: Any? get() = null

  protected fun planBasisChanged() {
    if (planned != wanted && !pending.isOutstanding) replan()
  }

  private var planned: PlanInputs = PlanInputs(qualityPolicy, exportSpec, null)

  private var standingRefused: Boolean = false

  private var requested: Composition? = null

  protected val pending: PendingLoad = PendingLoad()

  protected abstract val isGraphStanding: Boolean

  protected open val redrawsHeldFrames: Boolean get() = false

  final override fun heldRedrawInterval(): Duration? {
    if (!redrawsHeldFrames || loaded?.redrawsWhileHeld() != true) return null
    return plan
      ?.resolved
      ?.output
      ?.frameRate
      ?.period
  }

  final override fun landingOf(target: Duration): Duration = plan?.resolved?.seekLandingOf(target) ?: target

  protected open val shuttleRange: TimeRange? get() = null

  final override fun shuttleBounds(): ClosedRange<Duration>? =
    plan?.resolved?.let { shuttleBoundsOf(it.duration, it.frameRate, shuttleRange) }

  final override fun setComposition(
    request: SetCompositionRequest,
    callback: SetCompositionCallback,
  ): Cancellable {
    if (isReleased) {
      callback.onResult(SetCompositionResult.Superseded)
      return Cancellable { }
    }
    pending.supersede()
    requested = request.composition

    val change = diff(loaded, request.composition)
    if (change == CompositionDiff.Equal && isGraphStanding && planned == wanted && !standingRefused && !isFailed) {
      loaded = request.composition
      callback.onResult(SetCompositionResult.Success(plan?.resolved?.duration ?: Duration.ZERO))
      return Cancellable { }
    }

    return launchLoad(callback) { inputs -> load(change, request, inputs) }
  }

  private suspend fun load(
    change: CompositionDiff,
    request: SetCompositionRequest,
    inputs: PlanInputs,
  ) {
    val next =
      when (val result = planner.plan(request.composition, inputs.policy, inputs.spec)) {
        is PlanResult.Refused -> {
          return refuseLoad(result.error)
        }
        is PlanResult.Ready -> {
          result.plan
        }
      }

    val replanned = change == CompositionDiff.Equal && isGraphStanding
    val repolicied = inputs.policy != planned.policy
    val failing = standingRefused || isFailed
    val previous = plan?.resolved
    val relaid = previous != null && !previous.laysLike(next.resolved)
    if (replanned && !repolicied && !failing && !relaid && previous?.drawsLike(next.resolved) == true) {
      planned = inputs
      return pending.settle(SetCompositionResult.Success(next.resolved.duration))
    }

    val raised = replanned || repolicied || relaid
    when (val error = apply(if (raised) CompositionDiff.Structural else change, next, request)) {
      null -> {
        planned = inputs
        standingRefused = false
        syncHeldRedraw()
        pending.settle(SetCompositionResult.Success(next.resolved.duration))
      }
      else -> {
        refuseLoad(error)
      }
    }
  }

  private fun ResolvedComposition.drawsLike(other: ResolvedComposition): Boolean =
    hdr == other.hdr && hdrTransfer == other.hdrTransfer && output.frameRate == other.output.frameRate

  protected abstract suspend fun apply(
    change: CompositionDiff,
    next: P,
    request: SetCompositionRequest,
  ): PlaybackError?

  final override fun setQualityPolicy(policy: PreviewQualityPolicy) {
    if (this.policy == policy) return
    this.policy = policy

    if (!pending.isOutstanding) replan()
  }

  final override fun setExportSpec(spec: ExportSpec) {
    if (exportSpec == spec) return
    exportSpec = spec

    if (!pending.isOutstanding) replan()
  }

  private fun replan() {
    val composition = requested ?: return
    val request = SetCompositionRequest(composition)
    launchLoad({ }) { inputs -> load(diff(loaded, composition), request, inputs) }
  }

  private fun launchLoad(
    callback: SetCompositionCallback,
    load: suspend (PlanInputs) -> Unit,
  ): Cancellable {
    val job =
      scope.launch(start = CoroutineStart.LAZY) {
        val inputs = wanted
        try {
          load(inputs)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (
          @Suppress("TooGenericExceptionCaught") broken: Exception,
        ) {
          refuseLoad(
            PlaybackError.Underlying(null, broken.failureDetail()),
          )
        }
        if (wanted != inputs) replan()
      }

    val handle = pending.track(job, callback)
    job.start()
    return handle
  }

  private fun refuseLoad(error: PlaybackError) {
    standingRefused = true
    fail(error)
    pending.settle(SetCompositionResult.Failure(error))
  }

  protected abstract fun fail(error: PlaybackError)

  private data class PlanInputs(
    val policy: PreviewQualityPolicy,
    val spec: ExportSpec,
    val basis: Any?,
  )
}
