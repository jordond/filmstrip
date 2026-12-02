package dev.jordond.filmstrip.sample

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jordond.filmstrip.media.MediaSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

@Stable
internal class PresetLoader(
  private val scope: CoroutineScope,
  private val recorder: DiagnosticsRecorder,
  private val download: suspend (SamplePreset) -> MediaSource,
) {
  var loading: SamplePreset? by mutableStateOf(null)
    private set

  private var job: Job? = null

  fun load(
    preset: SamplePreset,
    onFailed: (String) -> Unit,
    onLoaded: (MediaSource) -> Unit,
  ) {
    if (loading != null) return

    loading = preset
    job =
      scope.launch {
        try {
          recorder.record("preset.download", "clip" to preset.fileName)
          val source = download(preset)
          ensureActive()
          onLoaded(source)
        } catch (cancellation: CancellationException) {
          throw cancellation
        } catch (failure: Throwable) {
          ensureActive()
          val reason = failure.message ?: "The download gave no reason."
          onFailed(reason)
          recorder.record("preset.failed", "clip" to preset.fileName, "reason" to reason)
        } finally {
          if (isActive) loading = null
        }
      }
  }

  fun cancel() {
    job?.cancel()
    loading = null
  }
}
