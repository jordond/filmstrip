package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.transition.MEDIA3_ONE_VIDEO_INPUT
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalFilmstripApi::class)
class AndroidTransitionLimitTest {
  private val probe = Media3ExportProbe()

  @Test
  fun aDissolveBetweenTwoClipsIsRefusedAtPlanTimeForTheOneVideoInput() =
    runTest(timeout = TIMEOUT) {
      val source = MediaSource.ofPath(probe.fixtureFile().path)
      val edit =
        compositionOf {
          clip(source)
          clip(source) { transitionIn(TransitionKind.Dissolve, 400.milliseconds) }
        }

      val verdict = probe.filmstrip.plan(edit, ExportSpec(heightPx = 240)).shouldBeInstanceOf<Verdict.Incapable>()

      val refusal = verdict.reasons.single().shouldBeInstanceOf<FilmstripError.InvalidComposition>()
      refusal.problem shouldBe CompositionProblem.TransitionUnsupported
      refusal.message shouldBe MEDIA3_ONE_VIDEO_INPUT
    }
}
