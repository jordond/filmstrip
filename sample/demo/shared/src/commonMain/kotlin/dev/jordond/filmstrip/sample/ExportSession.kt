package dev.jordond.filmstrip.sample

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.effects.overlay.OverlayBaker
import dev.jordond.filmstrip.effects.overlay.plan
import dev.jordond.filmstrip.export.Adjustment
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.media.toSourceOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Stable
public class ExportSession internal constructor(
  private val filmstrip: Filmstrip,
  private val scope: CoroutineScope,
  private val recorder: DiagnosticsRecorder,
  private val release: (MediaOutput) -> Unit,
  private val composition: () -> Composition?,
  private val spec: () -> ExportSpec,
  private val onStart: () -> Unit,
  private val onSucceeded: () -> Unit,
) {
  var planning: Boolean by mutableStateOf(false)
    private set
  var verdict: Verdict? by mutableStateOf(null)
    private set

  var exporting: Boolean by mutableStateOf(false)
    private set
  var exportProgress: ExportStatus.Progress? by mutableStateOf(null)
    private set
  var exportAdjustments: List<Adjustment> by mutableStateOf(emptyList())
    private set
  var exported: ExportStatus.Success? by mutableStateOf(null)
    internal set
  var exportedInfo: ProbeResult? by mutableStateOf(null)
    private set
  var exportFailure: FilmstripError? by mutableStateOf(null)
    private set

  private var exportJob: Job? = null
  private var exportGeneration = 0

  fun plan(overlays: OverlayBaker) {
    if (planning) return
    val composition = composition() ?: return
    verdict = null
    planning = true
    scope.launch {
      try {
        val result = filmstrip.plan(composition, spec(), overlays)
        verdict = result
        recorder.record("plan.done", "verdict" to (result::class.simpleName ?: "unknown"))
      } finally {
        planning = false
      }
    }
  }

  fun export(plan: ExportPlan) {
    exportJob?.cancel()
    clearExported()
    exportFailure = null
    exportProgress = null
    exportAdjustments = (verdict as? Verdict.Degraded)?.adjustments.orEmpty()
    onStart()

    val generation = ++exportGeneration
    exporting = true
    exportJob =
      scope.launch {
        try {
          filmstrip.export(plan, exportSink()).collect { status ->
            when (status) {
              is ExportStatus.Started -> {
                recorder.record("export.started", "path" to plan.path.toString())
              }
              is ExportStatus.Adjusted -> {
                exportAdjustments = status.adjustments
                recorder.record(
                  label = "export.adjusted",
                  detail =
                    status.adjustments
                      .groupBy({ it.kind.toString() }, { "${it.requested} -> ${it.resolved}" })
                      .mapValues { (_, values) -> values.joinToString(" | ") },
                )
              }
              is ExportStatus.Progress -> {
                exportProgress = status
              }
              is ExportStatus.Success -> {
                exported = status
                exportAdjustments = status.adjustments
                saveExport(status.output)
                exportedInfo = status.output.toSourceOrNull()?.let { filmstrip.probe(it) }
                recorder.record("export.succeeded", "output" to status.info.toString())
                onSucceeded()
              }
              is ExportStatus.Failure -> {
                exportFailure = status.error
                recorder.record(
                  label = "export.failed",
                  detail =
                    mapOf(
                      "error" to (status.error::class.simpleName ?: "unknown"),
                      "message" to status.error.message,
                    ),
                )
              }
            }
          }
        } finally {
          if (generation == exportGeneration) exporting = false
        }
      }
  }

  fun cancelExport() {
    exportJob?.cancel()
  }

  private fun clearExported() {
    exported?.let { release(it.output) }
    exported = null
    exportedInfo = null
  }

  internal fun reset() {
    verdict = null
    clearExported()
    exportFailure = null
    exportProgress = null
    exportAdjustments = emptyList()
  }
}
