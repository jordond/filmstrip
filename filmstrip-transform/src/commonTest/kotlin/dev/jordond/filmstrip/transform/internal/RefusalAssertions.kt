package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.FilmstripError
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

/**
 * Asserts this is an [FilmstripError.InvalidComposition] for [problem] on the track and clip it names, and returns it
 * so the message can still be read.
 */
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
