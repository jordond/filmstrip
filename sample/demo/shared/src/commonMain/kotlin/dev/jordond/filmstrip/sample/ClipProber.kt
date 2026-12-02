package dev.jordond.filmstrip.sample

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal class ClipProber(
  private val filmstrip: Filmstrip,
  private val scope: CoroutineScope,
  private val recorder: DiagnosticsRecorder,
  private val onProbed: () -> Unit,
) {
  private val jobs = mutableMapOf<ClipId, Job>()

  fun probe(
    clip: ClipEdit,
    source: MediaSource,
  ) {
    clip.probing = true
    jobs[clip.id] =
      scope.launch {
        try {
          val result = filmstrip.probe(source)
          ensureActive()
          clip.probed(result)
          when (result) {
            is ProbeResult.Success -> recorder.record("source.probed", "info" to result.info.toString())
            is ProbeResult.Failure -> recorder.record("source.unreadable", "error" to result.error.message)
          }
          onProbed()
        } finally {
          if (isActive) clip.probing = false
        }
      }
  }

  fun cancel(id: ClipId) {
    jobs.remove(id)?.cancel()
  }

  fun cancelAll() {
    jobs.values.forEach { it.cancel() }
    jobs.clear()
  }
}
