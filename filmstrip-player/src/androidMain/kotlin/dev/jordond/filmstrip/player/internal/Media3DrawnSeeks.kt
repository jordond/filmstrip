package dev.jordond.filmstrip.player.internal

import kotlin.concurrent.Volatile

internal class Media3DrawnSeeks {
  @Volatile
  var handled: Int = 0
    private set

  @Volatile
  var drawn: Int = 0
    private set

  private var settledBefore = true

  fun await(issued: Int) {
    if (handled == issued) return
    settledBefore = handled == drawn
    handled = issued
  }

  fun onHandled(
    issued: Int,
    skipped: Boolean,
  ): Boolean {
    await(issued)
    if (!skipped || !settledBefore || drawn == issued) return false
    drawn = issued
    return true
  }

  fun frameAfter(handled: Int): Boolean {
    if (handled == drawn) return false
    drawn = handled
    return true
  }
}
