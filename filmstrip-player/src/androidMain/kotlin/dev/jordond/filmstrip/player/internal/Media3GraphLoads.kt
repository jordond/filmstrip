package dev.jordond.filmstrip.player.internal

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal class Media3GraphLoads(
  private val scope: CoroutineScope,
) {
  private var issued = 0
  private var handedOver = 0

  fun issue(): Int = ++issued

  fun handOver(load: Int) {
    handedOver = load
  }

  fun report(block: () -> Unit) {
    val load = handedOver
    scope.launch { if (load == issued) block() }
  }
}
