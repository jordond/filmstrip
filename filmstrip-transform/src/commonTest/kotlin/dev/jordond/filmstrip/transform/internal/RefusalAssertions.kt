package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.FilmstripError
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

internal fun FilmstripError?.shouldBeRefusedFor(
  problem: CompositionProblem,
  trackIndex: Int? = null,
  clipIndex: Int? = null,
): FilmstripError.InvalidComposition {
  val refusal = shouldBeInstanceOf<FilmstripError.InvalidComposition>()
  refusal.problem shouldBe problem
  refusal.trackIndex shouldBe trackIndex
  refusal.clipIndex shouldBe clipIndex
  return refusal
}
