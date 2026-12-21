package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.avfoundation.internal.composition.AvComposition
import dev.jordond.filmstrip.player.PlaybackError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal class AvDrawFailure(
  private val scope: CoroutineScope,
  private val current: () -> AvComposition?,
  private val onFailed: (PlaybackError) -> Unit,
) {
  var error: PlaybackError? = null
    private set

  fun clear() {
    error = null
  }

  fun watch(composition: AvComposition) {
    composition.onChainFailure = { failure ->
      scope.launch {
        if (current() === composition) {
          val reported = failure.toPlaybackError()
          error = reported
          onFailed(reported)
        }
      }
    }
  }
}
