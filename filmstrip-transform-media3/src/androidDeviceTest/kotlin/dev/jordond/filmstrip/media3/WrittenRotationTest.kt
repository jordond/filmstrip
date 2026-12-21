package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.test.FrameCodes
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class WrittenRotationTest {
  @Test
  fun aTurnedFrameReadsEveryShownQuadrantFromTheStoredOneThatTurnsOntoIt() {
    val stored = Written(QUADRANTS, BT709, fullRange = false)
    val greys = CLOCKWISE.map { (fx, fy) -> stored.rgbAt(fx, fy).first }
    withClue("the unturned quadrants read $greys clockwise from the top left") {
      greys shouldBe greys.sorted().distinct()
    }

    TURNS.forEach { degrees ->
      val shown = Written(QUADRANTS, BT709, fullRange = false, rotationDegrees = degrees)
      CLOCKWISE.forEachIndexed { at, point ->
        val from = CLOCKWISE[(at - degrees / QUARTER_TURN).mod(CLOCKWISE.size)]
        withClue("turned $degrees degrees, the shown quadrant at $point") {
          shown.rgbAt(point.first, point.second) shouldBe stored.rgbAt(from.first, from.second)
        }
      }
    }
  }

  private companion object {
    const val BT709 = 1
    const val QUARTER_TURN = 90
    val TURNS = listOf(0, 90, 180, 270)

    val CLOCKWISE = listOf(0.25f to 0.25f, 0.75f to 0.25f, 0.75f to 0.75f, 0.25f to 0.75f)

    val STORED = Size(64, 32)

    val LUMA = listOf(40, 100, 160, 220)

    val QUADRANTS: FrameCodes =
      run {
        val luma =
          IntArray(STORED.width * STORED.height) { index ->
            val right = index % STORED.width >= STORED.width / 2
            val bottom = index / STORED.width >= STORED.height / 2
            LUMA[
              when {
                !right && !bottom -> 0
                right && !bottom -> 1
                right && bottom -> 2
                else -> 3
              },
            ]
          }
        val neutral = IntArray(STORED.width / 2 * (STORED.height / 2)) { NEUTRAL_CHROMA }
        FrameCodes(STORED, luma, neutral, neutral.copyOf())
      }

    const val NEUTRAL_CHROMA = 128
  }
}
