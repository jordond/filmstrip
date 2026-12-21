package dev.jordond.filmstrip.effects

import dev.jordond.filmstrip.color.BT2020_LUMA_B
import dev.jordond.filmstrip.color.BT2020_LUMA_G
import dev.jordond.filmstrip.color.BT2020_LUMA_R
import dev.jordond.filmstrip.color.HLG_SYSTEM_GAMMA
import dev.jordond.filmstrip.effect.FilterArgument
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.Sidecar
import kotlin.math.pow

internal object HlgGainTables {
  val LUMINANCE_ROWS: List<DoubleArray> =
    List(3) { doubleArrayOf(BT2020_LUMA_R.toDouble(), BT2020_LUMA_G.toDouble(), BT2020_LUMA_B.toDouble()) }

  private val first = KnotWarp(doublingKnots(LAST_NODE, FIRST_STEP))
  private val second =
    KnotWarp(
      doublingKnots(FIRST_STEP, SECOND_STEP).dropLast(1) + (FIRST_STEP to SECOND_HEAD) + (LAST_NODE to LAST_NODE),
    )

  val FIRST_WARP: LutTable by lazy { first.table() }

  val SECOND_WARP: LutTable by lazy { second.table() }

  val GAIN: LutTable by lazy {
    val gain = DoubleArray(MAX_1D_LEVEL) { luminanceAt(it).pow(HLG_SYSTEM_GAMMA - 1.0) }
    LutTable(List(3) { gain })
  }

  fun luminanceAt(node: Int): Double = first.inputAt(second.inputAt(node.toDouble())) / LAST_NODE
}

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

internal class KnotWarp(
  private val knots: List<Pair<Int, Int>>,
) {
  init {
    require(knots.first() == 0 to 0 && knots.last() == LAST_NODE to LAST_NODE) { "A warp runs from end to end" }
    require(knots.zipWithNext().all { (a, b) -> a.first < b.first && a.second < b.second }) { "A warp only climbs" }
  }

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

  fun inputAt(node: Double): Double {
    val (from, to) = knots.zipWithNext().first { (_, to) -> node <= to.second }
    return from.first + (node - from.second) * (to.first - from.first) / (to.second - from.second)
  }
}

private fun doublingKnots(
  top: Int,
  step: Int,
): List<Pair<Int, Int>> {
  val inputs = listOf(0) + generateSequence(1) { it * 2 }.takeWhile { it < top }.toList() + top
  return inputs.mapIndexed { index, input -> input to index * step }
}

private const val FIRST_STEP = 3855

private const val SECOND_STEP = 3459
private const val SECOND_HEAD = LAST_NODE - (LAST_NODE - FIRST_STEP) / 3
