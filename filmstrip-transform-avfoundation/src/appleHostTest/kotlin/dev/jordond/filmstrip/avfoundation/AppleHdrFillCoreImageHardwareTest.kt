package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.Filmstrip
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

/**
 * Core Image's HLG decode of a mid-range fill bar on a kept grade, held to the light its own display mapping gives.
 *
 * BT.2100 scales HLG scene light to display light by the scene's luminance raised to the system gamma less one.
 * ColorSync, which Core Image converts through, raises the mean of that luminance and the largest channel instead.
 * A grey reads the same either way, and a saturated color reads brighter by one factor on every channel. The file's
 * codes carry the shared signal, which AppleHdrFillHardwareTest holds on macOS, so the bar matches a video pixel of
 * the same signal inside Core Image and on a display.
 *
 * The `appleHostTest` source set is shared by `macosArm64Test` and `iosSimulatorArm64Test`.
 */
class AppleHdrFillCoreImageHardwareTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `core image reads an hlg fill bright by what its display mapping gives`() =
    runTest(timeout = TIMEOUT) {
      if (isSimulator()) {
        val off = filmstrip.exportedFrame(HdrTransfer.Hlg, MID_BLUE).lightOff(MID_BLUE)
        withClue("Core Image's HLG decode read the bar off by $off") {
          off.all { it in IOS_SIMULATOR_CORE_IMAGE_HLG_DRIFT }.shouldBeTrue()
        }
        return@runTest
      }

      for (color in listOf(MID_BLUE, MID_RED, MID_GREEN)) {
        val off = filmstrip.exportedFrame(HdrTransfer.Hlg, color).lightOff(color)
        val drift = coreImageHlgDrift(color)

        withClue("Core Image's HLG decode read the bar of ${color.toUInt().toString(HEX)} off by $off") {
          off.forEach { it shouldBe (drift plusOrMinus ENCODE_TOLERANCE) }
        }
      }
    }

  // How far above the shared light Core Image reads [color], as a fraction of it. ColorSync's own display mapping,
  // measured on macOS 26.6 by converting colors from its HLG space to linear BT.2020 with no video involved.
  private fun coreImageHlgDrift(color: Int): Float {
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

    // What a hardware encode at COLOR_READ_BITRATE leaves on the light of a flat color, largest on its dimmest channel.
    // Measured up to 0.0074 over the three bars.
    const val ENCODE_TOLERANCE = 0.01f

    // The simulator's encoder leaves the same bar lower, measured 6.58% to 7.25% where the mapping gives 7.76%.
    // Pinned from both ends, so a change to the decode shows up whichever way it moves.
    val IOS_SIMULATOR_CORE_IMAGE_HLG_DRIFT = 0.064f..0.074f
  }
}
