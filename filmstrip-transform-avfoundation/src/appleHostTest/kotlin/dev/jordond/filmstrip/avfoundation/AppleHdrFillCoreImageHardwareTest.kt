package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.BT2020_LUMA_B
import dev.jordond.filmstrip.color.BT2020_LUMA_G
import dev.jordond.filmstrip.color.BT2020_LUMA_R
import dev.jordond.filmstrip.color.HLG_SYSTEM_GAMMA
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.hlgSceneFromNits
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.test.isSimulator
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.math.pow
import kotlin.test.Test
import kotlin.time.Duration.Companion.minutes

class AppleHdrFillCoreImageHardwareTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `core image reads an hlg fill bright by what its display mapping gives`() =
    runTest(timeout = TIMEOUT) {
      if (isSimulator()) {
        val off = filmstrip.exportedFrame(HdrTransfer.Hlg, ArgbColor(MID_BLUE)).lightOff(ArgbColor(MID_BLUE))
        withClue("Core Image's HLG decode read the bar off by $off") {
          off.all { it in IOS_SIMULATOR_CORE_IMAGE_HLG_DRIFT }.shouldBeTrue()
        }
        return@runTest
      }

      for (color in listOf(MID_BLUE, MID_RED, MID_GREEN)) {
        val off = filmstrip.exportedFrame(HdrTransfer.Hlg, ArgbColor(color)).lightOff(ArgbColor(color))
        val drift = coreImageHlgDrift(ArgbColor(color))

        withClue("Core Image's HLG decode read the bar of ${color.toUInt().toString(HEX)} off by $off") {
          off.forEach { it shouldBe (drift plusOrMinus ENCODE_TOLERANCE) }
        }
      }
    }

  private fun coreImageHlgDrift(color: ArgbColor): Float {
    val nits = authoredHdrNits(color)
    val scene = hlgSceneFromNits(DoubleArray(3) { nits[it].toDouble() })
    val luminance = BT2020_LUMA_R * scene[0] + BT2020_LUMA_G * scene[1] + BT2020_LUMA_B * scene[2]
    val colorSync = (luminance + scene.max()) / 2
    return ((colorSync / luminance).pow(HLG_SYSTEM_GAMMA - 1) - 1).toFloat()
  }

  private companion object {
    val TIMEOUT = 5.minutes
    const val HEX = 16
    const val MID_RED = 0xFFCC3333.toInt()
    const val MID_GREEN = 0xFF33CC33.toInt()

    const val ENCODE_TOLERANCE = 0.01f

    val IOS_SIMULATOR_CORE_IMAGE_HLG_DRIFT = 0.064f..0.074f
  }
}
