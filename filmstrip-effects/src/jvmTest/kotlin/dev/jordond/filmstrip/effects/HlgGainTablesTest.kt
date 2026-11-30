package dev.jordond.filmstrip.effects

import dev.jordond.filmstrip.color.BT2020_LUMA_B
import dev.jordond.filmstrip.color.BT2020_LUMA_G
import dev.jordond.filmstrip.color.BT2020_LUMA_R
import dev.jordond.filmstrip.color.HLG_NOMINAL_PEAK_NITS
import dev.jordond.filmstrip.color.HLG_SYSTEM_GAMMA
import dev.jordond.filmstrip.color.SIXTEEN_BIT_MAX
import dev.jordond.filmstrip.color.TEN_BIT_LUMA_RANGE
import dev.jordond.filmstrip.color.hlgNitsFromScene
import dev.jordond.filmstrip.color.hlgSceneFromNits
import dev.jordond.filmstrip.color.hlgSignalFromScene
import dev.jordond.filmstrip.color.sceneFromHlgSignal
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.Sidecar
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.math.pow
import kotlin.test.Test

/**
 * The gain HLG scales scene light by, read off the tables the way lut1d reads them and held against core's.
 *
 * Every miss is counted in ten-bit codes of the signal the light encodes to, since that is what an export writes.
 */
class HlgGainTablesTest {
  @Test
  fun `the gain read off the tables lands a pixel on the code core's display light does`() {
    for (weights in COLORS) {
      for (codes in CODES_ABOVE_BLACK) {
        val scene = DoubleArray(3) { sceneFromHlgSignal(weights[it] * codes / TEN_BIT_LUMA_RANGE) }
        val read = codesOf(DoubleArray(3) { scene[it] * tableGain(scene) * PEAK_NITS })
        val expected = codesOf(hlgNitsFromScene(scene))

        for (channel in 0..2) {
          withClue("${weights.toList()} at $codes codes, channel $channel") {
            abs(read[channel] - expected[channel]) shouldBeLessThan CODE_TOLERANCE
          }
        }
      }
    }
  }

  // One table of every sixteen-bit level is what the warps replace. It has to miss, or this bound proves nothing.
  @Test
  fun `one plain table of the gain misses where the warped tables do not`() {
    val plain = DoubleArray(MAX_1D_LEVEL) { (it.toDouble() / LAST_NODE).pow(HLG_SYSTEM_GAMMA - 1.0) }
    val scene = DoubleArray(3) { sceneFromHlgSignal(BLUE[it] * NEAR_BLACK_CODES / TEN_BIT_LUMA_RANGE) }
    val luminance = luminanceOf(scene)
    val at = luminance * LAST_NODE
    val gain = lerp(plain, at)
    val read = codesOf(DoubleArray(3) { scene[it] * gain * PEAK_NITS })
    val expected = codesOf(hlgNitsFromScene(scene))

    (abs(read[2] - expected[2]) > CODE_TOLERANCE) shouldBe true
  }

  @Test
  fun `each warp is a line between whole nodes and the gain table inverts both`() {
    for (node in listOf(0, 1, HlgGainTables.GAIN.columns[0].size / 2, LAST_NODE)) {
      val luminance = HlgGainTables.luminanceAt(node)
      val first = lerp(HlgGainTables.FIRST_WARP.columns[0], luminance * LAST_NODE)
      val warped = lerp(HlgGainTables.SECOND_WARP.columns[0], first * LAST_NODE)

      withClue("node $node") { abs(warped * LAST_NODE - node) shouldBeLessThan NODE_TOLERANCE }
    }
  }

  @Test
  fun `the gain is a blend that multiplies the color planes by a fork of the frame and keeps its alpha`() {
    val tables = mutableListOf<Sidecar>()
    val node = tables.hlgDisplayGain()

    node.name shouldBe "blend"
    node.arguments.associate { it.key to it.value } shouldBe
      mapOf("c0_mode" to "multiply", "c1_mode" to "multiply", "c2_mode" to "multiply", "c3_mode" to "normal")
    node.fork.map(FilterNode::name) shouldBe listOf("colorchannelmixer", "lut1d", "lut1d", "lut1d")
    tables.size shouldBe 3
  }

  // The luminance through both warps and the gain table, each read on the line between two entries in a float, the
  // way lut1d reads a float plane.
  private fun tableGain(scene: DoubleArray): Double {
    val luminance = luminanceOf(scene).toFloat().toDouble()
    val first = lerp(HlgGainTables.FIRST_WARP.columns[0], luminance * LAST_NODE)
    val second = lerp(HlgGainTables.SECOND_WARP.columns[0], first * LAST_NODE)
    return lerp(HlgGainTables.GAIN.columns[0], second * LAST_NODE)
  }

  private fun lerp(
    column: DoubleArray,
    at: Double,
  ): Double {
    val clamped = at.coerceIn(0.0, column.lastIndex.toDouble()).toFloat()
    val below = clamped.toInt()
    val above = minOf(below + 1, column.lastIndex)
    val low = column[below].toFloat()
    return (low + (column[above].toFloat() - low) * (clamped - below)).toDouble()
  }

  private fun luminanceOf(scene: DoubleArray): Double =
    BT2020_LUMA_R * scene[0] + BT2020_LUMA_G * scene[1] + BT2020_LUMA_B * scene[2]

  // Display light as the ten-bit codes above black its HLG signal sits at, not rounded.
  private fun codesOf(nits: DoubleArray): DoubleArray {
    val scene = hlgSceneFromNits(nits)
    return DoubleArray(3) { hlgSignalFromScene(scene[it]) * TEN_BIT_LUMA_RANGE }
  }

  private companion object {
    const val PEAK_NITS = HLG_NOMINAL_PEAK_NITS.toDouble()
    const val CODE_TOLERANCE = 0.01
    const val NODE_TOLERANCE = 0.01
    const val NEAR_BLACK_CODES = 1.0
    val BLUE = doubleArrayOf(0.0, 0.0, 1.0)

    // Grey, each primary, and a color with every channel at a level of its own.
    val COLORS =
      listOf(doubleArrayOf(1.0, 1.0, 1.0), doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, 1.0, 0.0), BLUE) +
        doubleArrayOf(0.9, 0.35, 0.6)

    // A sixteen-bit level under a ten-bit code, the first codes off black, the middle of the range and its top.
    val CODES_ABOVE_BLACK =
      listOf(
        TEN_BIT_LUMA_RANGE.toDouble() / SIXTEEN_BIT_MAX,
        0.1,
        NEAR_BLACK_CODES,
        2.0,
        6.0,
        30.0,
        TEN_BIT_LUMA_RANGE * 0.25,
        TEN_BIT_LUMA_RANGE * 0.5,
        TEN_BIT_LUMA_RANGE * 0.75,
        TEN_BIT_LUMA_RANGE.toDouble(),
      )
  }
}
