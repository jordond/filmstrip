package dev.jordond.filmstrip.player.internal

internal sealed interface PlanResult<out P, out E> {
  class Ready<out P>(
    val plan: P,
  ) : PlanResult<P, Nothing>

  class Refused<out E>(
    val error: E,
  ) : PlanResult<Nothing, E>
}
