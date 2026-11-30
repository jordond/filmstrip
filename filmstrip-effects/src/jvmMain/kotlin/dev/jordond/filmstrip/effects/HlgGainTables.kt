package dev.jordond.filmstrip.effects

import dev.jordond.filmstrip.color.BT2020_LUMA_B
import dev.jordond.filmstrip.color.BT2020_LUMA_G
import dev.jordond.filmstrip.color.BT2020_LUMA_R
import dev.jordond.filmstrip.color.HLG_SYSTEM_GAMMA
import dev.jordond.filmstrip.effect.FilterArgument
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.Sidecar
import kotlin.math.pow

/**
 * The tables that read the gain HLG's opto-optical transfer scales a pixel's scene light by, off its luminance.
 *
 * The gain is the luminance raised to [HLG_SYSTEM_GAMMA] less one, which climbs off black faster than any one table
 * of [MAX_1D_LEVEL] entries follows. So the luminance goes through [FIRST_WARP] and [SECOND_WARP] ahead of [GAIN].
 * Each warp spends the same share of its nodes on every doubling of its input, and the second does so again inside
 * the first node of the first, so the nodes of [GAIN] sit closer together the darker the luminance they hold.
 */
internal object HlgGainTables {
  /**
   * The mixer rows that write a pixel's BT.2020 luminance to its red, green and blue planes alike.
   */
  val LUMINANCE_ROWS: List<DoubleArray> =
    List(3) { doubleArrayOf(BT2020_LUMA_R.toDouble(), BT2020_LUMA_G.toDouble(), BT2020_LUMA_B.toDouble()) }

  private val first = KnotWarp(doublingKnots(LAST_NODE, FIRST_STEP))
  private val second =
    KnotWarp(
      doublingKnots(FIRST_STEP, SECOND_STEP).dropLast(1) + (FIRST_STEP to SECOND_HEAD) + (LAST_NODE to LAST_NODE),
    )

  /**
   * The warp the luminance goes through first, which gives every doubling of it the same number of nodes.
   */
  val FIRST_WARP: LutTable by lazy { first.table() }

  /**
   * The warp after [FIRST_WARP], which does the same again for the luminance its first node holds.
   */
  val SECOND_WARP: LutTable by lazy { second.table() }

  /**
   * The gain of the luminance each node stands for once both warps have run.
   */
  val GAIN: LutTable by lazy {
    val gain = DoubleArray(MAX_1D_LEVEL) { luminanceAt(it).pow(HLG_SYSTEM_GAMMA - 1.0) }
    LutTable(List(3) { gain })
  }

  /**
   * The luminance, as a fraction of the scene's peak, that both warps take to [node] of [GAIN].
   */
  fun luminanceAt(node: Int): Double = first.inputAt(second.inputAt(node.toDouble())) / LAST_NODE
}

/**
 * The node that scales each color plane of scene light by the gain of the pixel's luminance, adding the tables it
 * reads to this list.
 *
 * A copy of the frame is mixed down to its luminance and read through [HlgGainTables], and `blend` multiplies the
 * frame by it plane by plane. The alpha plane is left as the frame's own.
 */
internal fun MutableList<Sidecar>.hlgDisplayGain(): FilterNode =
  FilterNode(
    "blend",
    listOf(
      "c0_mode",
      "c1_mode",
      "c2_mode",
    ).map { FilterArgument(it, "multiply") } + FilterArgument("c3_mode", "normal"),
    listOf(
      mixer(HlgGainTables.LUMINANCE_ROWS),
      lut1d(HlgGainTables.FIRST_WARP, LINEAR),
      lut1d(HlgGainTables.SECOND_WARP, LINEAR),
      lut1d(HlgGainTables.GAIN, LINEAR),
    ),
  )

/**
 * A piecewise-linear warp over the nodes of a [MAX_1D_LEVEL] table, running on a line between each pair of [knots].
 *
 * A knot is an input node and the output node the warp takes it to. Both are whole nodes, so lut1d interpolates the
 * warp exactly, and the lines of a table read after it meet on that table's own nodes.
 */
internal class KnotWarp(
  private val knots: List<Pair<Int, Int>>,
) {
  init {
    require(knots.first() == 0 to 0 && knots.last() == LAST_NODE to LAST_NODE) { "A warp runs from end to end" }
    require(knots.zipWithNext().all { (a, b) -> a.first < b.first && a.second < b.second }) { "A warp only climbs" }
  }

  /**
   * The warp as a table, the same for all three planes.
   *
   * Entry `n` is where the warp takes an input on node `n`, as a fraction of the last node.
   */
  fun table(): LutTable {
    val out = DoubleArray(MAX_1D_LEVEL)
    knots.zipWithNext().forEach { (from, to) ->
      for (node in from.first..to.first) {
        val along = (node - from.first).toDouble() / (to.first - from.first)
        out[node] = (from.second + along * (to.second - from.second)) / LAST_NODE
      }
    }
    return LutTable(List(3) { out })
  }

  /**
   * The input, in nodes, that the warp takes to output [node].
   *
   * This is the inverse of [table], and a table read after the warp is built on it.
   */
  fun inputAt(node: Double): Double {
    val (from, to) = knots.zipWithNext().first { (_, to) -> node <= to.second }
    return from.first + (node - from.second) * (to.first - from.first) / (to.second - from.second)
  }
}

// Knots that give node 0 to 1 of the input, and every doubling after it up to [top], [step] nodes of the output each.
private fun doublingKnots(
  top: Int,
  step: Int,
): List<Pair<Int, Int>> {
  val inputs = listOf(0) + generateSequence(1) { it * 2 }.takeWhile { it < top }.toList() + top
  return inputs.mapIndexed { index, input -> input to index * step }
}

// Seventeen doublings span the 65535 steps of a table, and 3855 nodes for each fills it exactly.
private const val FIRST_STEP = 3855

// Thirteen doublings span the first warp's first step. Each takes this many nodes, and the last one runs on to
// SECOND_HEAD, so the rest of the table falls on a line of one node in three, which takes every knot of the first warp
// to a whole node.
private const val SECOND_STEP = 3459
private const val SECOND_HEAD = LAST_NODE - (LAST_NODE - FIRST_STEP) / 3
