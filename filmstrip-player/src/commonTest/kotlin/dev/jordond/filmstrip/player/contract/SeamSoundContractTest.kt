package dev.jordond.filmstrip.player.contract

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

interface SeamSoundBackend : ClipParityBackend {
  suspend fun soundOf(composition: Composition): HeardSound
}

abstract class SeamSoundContractTest(
  backend: SeamSoundBackend,
) : SeamSoundBackend by backend {
  @Test
  fun cellSoundAtASeamOnAnAccessUnit() = assertExportSeam(ON_A_UNIT)

  @Test
  fun cellSoundAtASeamAMillisecondIntoAnAccessUnit() = assertExportSeam(JUST_PAST_A_UNIT)

  @Test
  fun cellSoundAtASeamNearTheMiddleOfAnAccessUnit() = assertExportSeam(MIDDLE_OF_A_UNIT)

  private fun assertExportSeam(b: Duration) =
    contractTest { _ ->
      val edit = seamEdit(b)
      val measured = measureSeam(soundOf(edit), seamAt = b)
      withClue("the file's seam at $b held a quiet run of ${measured.quietRun} against ${SHARED_SEAM_BOUND.quietRun}") {
        (measured.quietRun <= SHARED_SEAM_BOUND.quietRun).shouldBeTrue()
      }
      withClue("the file's tone stepped by ${measured.phaseStep} at $b against ${SHARED_SEAM_BOUND.phaseStep}") {
        (measured.phaseStep.absoluteValue <= SHARED_SEAM_BOUND.phaseStep).shouldBeTrue()
      }
    }

  private fun seamEdit(b: Duration): Composition =
    Composition(
      listOf(
        Track(listOf(Clip(fixtureClip, TimeRange.of(Duration.ZERO, b)), Clip(fixtureClip, TimeRange.of(b, b + LATER)))),
      ),
    )

  private companion object {
    val LATER = 500.milliseconds

    val ON_A_UNIT = 512.milliseconds
    val JUST_PAST_A_UNIT = 513.milliseconds
    val MIDDLE_OF_A_UNIT = 501.milliseconds
  }
}
