package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.color.PQ_PEAK_NITS
import dev.jordond.filmstrip.effects.color.Contrast
import dev.jordond.filmstrip.effects.color.Saturation
import dev.jordond.filmstrip.effects.color.contrast
import dev.jordond.filmstrip.effects.color.saturation
import dev.jordond.filmstrip.effects.color.transformHlgCodes
import dev.jordond.filmstrip.effects.color.transformNits
import dev.jordond.filmstrip.media.HdrTransfer
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.minutes

class AppleHdrColorGradeHardwareTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `a contrast on a PQ grade pivots where the shared reading says`() =
    runTest(timeout = TIMEOUT) {
      filmstrip.assertSofterContrastPivots(identityLight(HdrTransfer.Pq))
    }

  @Test
  fun `a saturation on a PQ grade mixes what the shared reading says`() =
    runTest(timeout = TIMEOUT) {
      val lit = identityLight(HdrTransfer.Pq)
      val graded = filmstrip.exportedGradeLight(hdrFixture(HdrTransfer.Pq)) { saturation(MUTED) }
      val matrix = matrixOf(Saturation(MUTED))
      val expected = matrix.transformNits(lit[0], lit[1], lit[2], HdrTransfer.Pq)

      assertGraded(matrix, expected, graded, SATURATION_DRIFT, lit, HdrTransfer.Pq)
    }

  @Test
  fun `an HLG grade lands where the shared reading says`() =
    runTest(timeout = TIMEOUT) {
      val lit = identityLight(HdrTransfer.Hlg)
      val graded =
        filmstrip.exportedGradeLight(hdrFixture(HdrTransfer.Hlg)) { contrast(SOFTER_CONTRAST).saturation(MUTED) }
      val matrix = matrixOf(Contrast(SOFTER_CONTRAST), Saturation(MUTED))
      val codes = hlgCodesOfNits(lit)
      val expected = nitsOfHlgCodes(matrix.transformHlgCodes(codes[0], codes[1], codes[2]).toList()).toFloatArray()

      assertGraded(matrix, expected, graded, HLG_GRADE_DRIFT, lit, HdrTransfer.Hlg)
    }

  @Test
  fun `a channel pushed past the peak lands on the format's ceiling`() =
    runTest(timeout = TIMEOUT) {
      val lit = identityLight(HdrTransfer.Pq)
      val graded = filmstrip.exportedGradeLight(hdrFixture(HdrTransfer.Pq)) { contrast(HARSH) }
      val expected = matrixOf(Contrast(HARSH)).transformNits(lit[0], lit[1], lit[2], HdrTransfer.Pq)

      val clipped = lit.litChannels().filter { expected[it] >= PQ_PEAK_NITS * HEADROOM }
      withClue("no channel of $lit reached the ceiling under a contrast of $HARSH") {
        clipped.isNotEmpty().shouldBeTrue()
      }
      clipped.forEach { channel ->
        withClue(
          "channel $channel asked for ${expected[channel]} nits and read ${graded[channel]}, short of the " +
            "format's own ceiling",
        ) {
          (graded[channel] > lit[channel] && graded[channel] >= PQ_PEAK_NITS * HEADROOM).shouldBeTrue()
        }
      }
    }

  private suspend fun identityLight(transfer: HdrTransfer): List<Float> =
    identities.getOrPut(transfer) { filmstrip.exportedGradeLight(hdrFixture(transfer)) { contrast(1f) } }

  private companion object {
    val TIMEOUT = 5.minutes

    val identities = mutableMapOf<HdrTransfer, List<Float>>()

    const val HARSH = 2f
    const val MUTED = 0.5f

    const val SATURATION_DRIFT = 0.04f

    const val HLG_GRADE_DRIFT = 0.02f

    const val HEADROOM = 0.9f
  }
}
