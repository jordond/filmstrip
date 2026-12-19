package dev.jordond.filmstrip.player.internal.thumbnail

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class SerialReadbacks(
  private val dispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
) {
  suspend fun <T> run(lower: () -> T): T = withContext(dispatcher) { lower() }
}
