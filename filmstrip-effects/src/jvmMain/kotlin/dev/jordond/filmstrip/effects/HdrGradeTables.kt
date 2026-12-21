package dev.jordond.filmstrip.effects

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.color.BT2020_CHROMA_SHIFT
import dev.jordond.filmstrip.color.BT2020_DECODE_ROWS
import dev.jordond.filmstrip.color.BT2020_ENCODE_ROWS
import dev.jordond.filmstrip.color.SIXTEEN_BIT_MAX
import dev.jordond.filmstrip.color.TEN_BIT_CHROMA_MID
import dev.jordond.filmstrip.color.TEN_BIT_CHROMA_RANGE
import dev.jordond.filmstrip.color.TEN_BIT_LUMA_FLOOR
import dev.jordond.filmstrip.color.TEN_BIT_LUMA_RANGE
import dev.jordond.filmstrip.color.TEN_BIT_MAX_CODE
import dev.jordond.filmstrip.color.TEN_TO_SIXTEEN_BITS
import dev.jordond.filmstrip.color.hlgDisplayNitsFromSignal
import dev.jordond.filmstrip.color.hlgSignalFromDisplayNits
import dev.jordond.filmstrip.color.nitsFromPqSignal
import dev.jordond.filmstrip.color.nitsFromSdrSignal
import dev.jordond.filmstrip.color.peakNits
import dev.jordond.filmstrip.color.pqSignalFromNits
import dev.jordond.filmstrip.color.sceneFromHlgSignal
import dev.jordond.filmstrip.color.sdrSignalCeiling
import dev.jordond.filmstrip.color.sdrSignalCeilingDouble
import dev.jordond.filmstrip.color.sdrSignalFromNits
import dev.jordond.filmstrip.effect.PlaneLanes
import dev.jordond.filmstrip.effect.Sidecar
import dev.jordond.filmstrip.effects.color.ColorMatrix
import dev.jordond.filmstrip.effects.color.isDiagonal
import dev.jordond.filmstrip.media.HdrTransfer
import java.util.Formatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * The most entries ffmpeg's lut1d holds a channel, its own `MAX_1D_LEVEL`.
 *
 * One more than the largest sixteen-bit sample, so a table this size has an entry for every sample the lanes put on a
 * float plane and a nearest lookup lands on the sample's own entry.
 */
@InternalFilmstripApi
public const val MAX_1D_LEVEL: Int = 65536

/**
 * A table for ffmpeg's lut1d, one column each for the red, green and blue planes.
 *
 * Entry `i` of a column is what an input of `i / (size - 1)` reads. lut1d clamps its input to the range zero to one
 * first, so a table also floors a negative input and caps one past the top.
 *
 * @property columns The red, green and blue columns, each with one entry per step of the table.
 */
@InternalFilmstripApi
public class LutTable(
  public val columns: List<DoubleArray>,
) {
  /**
   * The table as a `.cube` file, each entry printed to nine significant digits, which is all a float holds.
   *
   * Written once and kept, since the tables a grade shares are each read by every grade on the same transfer.
   */
  public val sidecar: Sidecar by lazy { Sidecar(cube1d(columns), CUBE_EXTENSION) }
}

internal class PlaneMix(
  val rows: List<DoubleArray>,
  val bias: DoubleArray?,
) {
  val sidecar: Sidecar by lazy {
    Sidecar(cube3d(rows, checkNotNull(bias) { "A mix with no bias runs as a mixer." }), CUBE_EXTENSION)
  }
}

internal class HdrGradeTables(
  matrix: ColorMatrix,
  transfer: HdrTransfer,
) {
  private val weights =
    listOf(
      doubleArrayOf(matrix.rr.toDouble(), matrix.rg.toDouble(), matrix.rb.toDouble()),
      doubleArrayOf(matrix.gr.toDouble(), matrix.gg.toDouble(), matrix.gb.toDouble()),
      doubleArrayOf(matrix.br.toDouble(), matrix.bg.toDouble(), matrix.bb.toDouble()),
    )

  private val bias =
    floatArrayOf(matrix.rBias, matrix.gBias, matrix.bBias).map { (it / transfer.sdrSignalCeiling).toDouble() }

  private val top: Int =
    floor(LAST_NODE / maxOf(1.0, reach(), weights.maxOf { row -> row.maxOf { abs(it) } } / MIXER_GAIN)).toInt()

  val span: Double = LAST_NODE.toDouble() / top

  val decodeWarp: LutTable? = if (transfer == HdrTransfer.Pq) DECODE_WARP_TABLE else null

  val curve: LutTable

  val mix: PlaneMix?

  val encodeWarp: LutTable

  val encode: LutTable

  init {
    val warp = if (transfer == HdrTransfer.Pq) DECODE_WARP else null
    if (matrix.isDiagonal) {
      val decoded = decodeCurve(transfer, warp)
      curve = LutTable(List(3) { c -> DoubleArray(MAX_1D_LEVEL) { (weights[c][c] * decoded[it] + bias[c]) / span } })
      mix = null
    } else {
      curve = decodeTables.getValue(transfer)
      val rows = weights.map { row -> DoubleArray(3) { row[it] / span } }
      mix = PlaneMix(rows, if (bias.all { it == 0.0 }) null else DoubleArray(3) { bias[it] / span })
    }
    val (warpTable, encodeTable) =
      if (top == LAST_NODE) sharedEncodeTables.getValue(transfer) else encodeTablesFor(transfer, top)
    encodeWarp = warpTable
    encode = encodeTable
  }

  private fun reach(): Double =
    weights.indices.maxOf { row -> weights[row].sumOf { maxOf(it, 0.0) } + maxOf(bias[row], 0.0) }

  companion object {
    val CODE_CENTRES: LutTable by lazy {
      val codes = DoubleArray(MAX_1D_LEVEL) { it.toDouble() / TEN_TO_SIXTEEN_BITS }
      val luma = DoubleArray(MAX_1D_LEVEL) { (codes[it] - TEN_BIT_LUMA_FLOOR) / TEN_BIT_LUMA_RANGE }
      val chroma = DoubleArray(MAX_1D_LEVEL) { (codes[it] - TEN_BIT_CHROMA_MID) / TEN_BIT_CHROMA_RANGE }
      LutTable(LANE_ROWS.map { if (it == LUMA_ROW) luma else chroma })
    }

    val DECODE_ROWS: List<DoubleArray> =
      List(3) { out -> DoubleArray(3) { lane -> BT2020_DECODE_ROWS[out][LANE_ROWS[lane]] } }

    val ENCODE_ROWS: List<DoubleArray> =
      LANE_ROWS.map { row ->
        val range = if (row == LUMA_ROW) TEN_BIT_LUMA_RANGE else TEN_BIT_CHROMA_RANGE
        DoubleArray(3) { BT2020_ENCODE_ROWS[row][it] * range / TEN_BIT_MAX_CODE }
      }

    val CODE_STEPS: LutTable by lazy {
      val steps =
        DoubleArray(TEN_BIT_MAX_CODE + 1) { minOf(it + TEN_BIT_LUMA_FLOOR, TEN_BIT_MAX_CODE) * SIXTEEN_PER_TEN }
      LutTable(List(3) { steps })
    }

    val LIGHT_WARP: LutTable get() = DECODE_WARP_TABLE

    fun lightCurve(transfer: HdrTransfer): LutTable = lightTables.getValue(transfer)

    private val DECODE_WARP = SegmentWarp(DECODE_KNEE, WARP_STRETCH, LAST_NODE)
    private val DECODE_WARP_TABLE by lazy { DECODE_WARP.table() }

    private val decodeTables: Map<HdrTransfer, LutTable> by lazy {
      HdrTransfer.entries.associateWith { transfer ->
        val decoded = decodeCurve(transfer, if (transfer == HdrTransfer.Pq) DECODE_WARP else null)
        LutTable(List(3) { decoded })
      }
    }

    private val lightTables: Map<HdrTransfer, LutTable> by lazy {
      HdrTransfer.entries.associateWith { transfer ->
        val light = DoubleArray(MAX_1D_LEVEL) { linearFromSignal(transfer, DECODE_WARP.inputAt(it)) }
        LutTable(List(3) { light })
      }
    }

    private val sharedEncodeTables: Map<HdrTransfer, Pair<LutTable, LutTable>> by lazy {
      HdrTransfer.entries.associateWith { encodeTablesFor(it, LAST_NODE) }
    }
  }
}

internal fun scaledSdrFromSignal(
  transfer: HdrTransfer,
  signal: Double,
): Double {
  val sdr =
    when (transfer) {
      HdrTransfer.Pq -> sdrSignalFromNits(nitsFromPqSignal(signal))
      HdrTransfer.Hlg -> sdrSignalFromNits(hlgDisplayNitsFromSignal(signal))
    }
  return sdr / transfer.sdrSignalCeilingDouble
}

internal fun linearFromSignal(
  transfer: HdrTransfer,
  signal: Double,
): Double =
  when (transfer) {
    HdrTransfer.Pq -> nitsFromPqSignal(signal) / transfer.peakNits
    HdrTransfer.Hlg -> sceneFromHlgSignal(signal)
  }

internal fun signalFromScaledSdr(
  transfer: HdrTransfer,
  scaled: Double,
): Double {
  val nits = nitsFromSdrSignal(scaled.coerceIn(0.0, 1.0) * transfer.sdrSignalCeilingDouble)
  return when (transfer) {
    HdrTransfer.Pq -> pqSignalFromNits(nits)
    HdrTransfer.Hlg -> hlgSignalFromDisplayNits(nits)
  }
}

internal class SegmentWarp(
  knee: Double,
  stretch: Double,
  private val top: Int,
) {
  private val kneeIn = (knee * top).roundToInt().coerceAtLeast(1)
  private val kneeOut = (stretch * kneeIn).roundToInt().coerceAtMost(LAST_NODE - 1)

  fun table(): LutTable {
    val out =
      DoubleArray(MAX_1D_LEVEL) { node ->
        when {
          node <= kneeIn -> node.toDouble() * kneeOut / kneeIn
          node > top -> LAST_NODE.toDouble()
          else -> kneeOut + (LAST_NODE - kneeOut).toDouble() * (node - kneeIn) / (top - kneeIn)
        } / LAST_NODE
      }
    return LutTable(List(3) { out })
  }

  fun inputAt(node: Int): Double {
    val at =
      if (node <= kneeOut) {
        node.toDouble() * kneeIn / kneeOut
      } else {
        kneeIn + (node - kneeOut).toDouble() * (top - kneeIn) / (LAST_NODE - kneeOut)
      }
    return at / top
  }
}

private fun decodeCurve(
  transfer: HdrTransfer,
  warp: SegmentWarp?,
): DoubleArray =
  DoubleArray(MAX_1D_LEVEL) { node ->
    scaledSdrFromSignal(transfer, warp?.inputAt(node) ?: (node.toDouble() / LAST_NODE))
  }

private fun encodeTablesFor(
  transfer: HdrTransfer,
  top: Int,
): Pair<LutTable, LutTable> {
  val warp = SegmentWarp(ENCODE_KNEE, WARP_STRETCH, top)
  val signal = DoubleArray(MAX_1D_LEVEL) { signalFromScaledSdr(transfer, warp.inputAt(it)) }
  return warp.table() to LutTable(List(3) { c -> DoubleArray(MAX_1D_LEVEL) { signal[it] + BT2020_CHROMA_SHIFT[c] } })
}

private fun cube1d(columns: List<DoubleArray>): ByteArray {
  val text = StringBuilder(columns[0].size * CUBE_ROW_CHARS).append("LUT_1D_SIZE ${columns[0].size}\n")
  val formatter = Formatter(text, Locale.ROOT)
  columns[0].indices.forEach { formatter.format(CUBE_ROW, columns[0][it], columns[1][it], columns[2][it]) }
  return text.toString().encodeToByteArray()
}

private fun cube3d(
  rows: List<DoubleArray>,
  bias: DoubleArray,
): ByteArray {
  val text = StringBuilder("LUT_3D_SIZE 2\n")
  val formatter = Formatter(text, Locale.ROOT)
  for (blue in 0..1) {
    for (green in 0..1) {
      for (red in 0..1) {
        val out = DoubleArray(3) { rows[it][0] * red + rows[it][1] * green + rows[it][2] * blue + bias[it] }
        formatter.format(CUBE_ROW, out[0], out[1], out[2])
      }
    }
  }
  return text.toString().encodeToByteArray()
}

private val LANE_ROWS: List<Int> = listOf("r", "g", "b").map { PlaneLanes.RGB_SLOTS.indexOf(it) }

private val LUMA_ROW: Int = PlaneLanes.YCBCR_SLOTS.indexOf("y")

internal const val LAST_NODE: Int = MAX_1D_LEVEL - 1

private const val SIXTEEN_PER_TEN = TEN_TO_SIXTEEN_BITS.toDouble() / SIXTEEN_BIT_MAX

private const val MIXER_GAIN = 2.0

private const val DECODE_KNEE = 0.0002
private const val ENCODE_KNEE = 0.001
private const val WARP_STRETCH = 100.0

private const val CUBE_EXTENSION = "cube"
private const val CUBE_ROW = "%.9g %.9g %.9g\n"
private const val CUBE_ROW_CHARS = 48
