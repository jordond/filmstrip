package dev.jordond.filmstrip.effects

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.color.BT2020_CHROMA_SHIFT
import dev.jordond.filmstrip.effect.FilterArgument
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.PlaneLanes
import dev.jordond.filmstrip.effect.Sidecar
import dev.jordond.filmstrip.effects.color.ColorMatrix
import dev.jordond.filmstrip.media.HdrTransfer

/**
 * The red, green and blue planes of the pixel geq is writing, as it reads them.
 *
 * An expression built on these reads each channel at the pixel's own position.
 */
@InternalFilmstripApi
public val PIXEL: List<String> = listOf("r(X,Y)", "g(X,Y)", "b(X,Y)")

/**
 * The nodes that carry the grade's ten-bit Y'CbCr onto planar float, each plane holding one code.
 *
 * The frame is tagged limited range, since the grade's codes are video range whatever the frame is tagged with, and a
 * [PlaneLanes] node carries luma, Cb and Cr onto float planes one plane at a time. [signalFromGrade] reads the R'G'B'
 * signal off the planes they leave.
 */
@InternalFilmstripApi
public val GRADE_TO_FLOAT: List<FilterNode> =
  listOf(FilterNode("setrange", "range" to "limited"), PlaneLanes.node(listOf("y", "u", "v"), FLOAT_RGB))

internal val GRADE_WITH_ALPHA_TO_FLOAT: List<FilterNode> =
  listOf(
    FilterNode("setrange", "range" to "limited"),
    PlaneLanes.node(listOf("y", "u", "v", "a"), PlaneLanes.WITH_ALPHA.format),
  )

/**
 * The nodes that read the planes [GRADE_TO_FLOAT] leaves as each pixel's red, green and blue signal, adding the tables
 * they read to this list of sidecars.
 *
 * [HdrGradeTables.CODE_CENTRES] picks out each plane's code and [HdrGradeTables.DECODE_ROWS] mixes them into R'G'B'.
 * lut1d clamps whatever reads the signal next to the range zero to one, which is where a code outside video range
 * decodes past.
 */
@InternalFilmstripApi
public fun MutableList<Sidecar>.signalFromGrade(): List<FilterNode> =
  listOf(lut1d(HdrGradeTables.CODE_CENTRES, NEAREST), mixer(HdrGradeTables.DECODE_ROWS))

internal fun MutableList<Sidecar>.shiftedSignalToGrade(alpha: Boolean = false): List<FilterNode> =
  listOf(mixer(HdrGradeTables.ENCODE_ROWS), lut1d(HdrGradeTables.CODE_STEPS, NEAREST)) +
    if (alpha) CODES_WITH_ALPHA_TO_GRADE else CODES_TO_GRADE

/**
 * A lut1d that reads [table] with [interp] sampling, adding the table's sidecar to this list.
 *
 * [interp] is [NEAREST] or [LINEAR].
 */
@InternalFilmstripApi
public fun MutableList<Sidecar>.lut1d(
  table: LutTable,
  interp: String,
): FilterNode {
  add(table.sidecar)
  return FilterNode("lut1d", "file" to table.sidecar.placeholder, "interp" to interp)
}

internal val CODES_TO_GRADE: List<FilterNode> =
  listOf(
    FilterNode("format", "pix_fmts" to WIDE_RGB),
    FilterNode("mergeplanes", "map1p" to "1", "map2p" to "2", "format" to WIDE_YUV),
    UNDITHERED,
    FilterNode("format", "pix_fmts" to GRADE_YUV),
  )

private val UNDITHERED: FilterNode get() = FilterNode("scale", "sws_dither" to "none")

private val CODES_WITH_ALPHA_TO_GRADE: List<FilterNode> =
  listOf(
    FilterNode("format", "pix_fmts" to WIDE_RGBA),
    FilterNode("mergeplanes", "map1p" to "1", "map2p" to "2", "map3p" to "3", "format" to WIDE_YUVA),
    UNDITHERED,
    FilterNode("format", "pix_fmts" to GRADE_YUVA),
  )

internal fun gradedOnTables(
  matrix: ColorMatrix,
  transfer: HdrTransfer,
): FilterFragment {
  val tables = HdrGradeTables(matrix, transfer)
  val sidecars = mutableListOf<Sidecar>()
  val chain =
    buildList {
      addAll(GRADE_WITH_ALPHA_TO_FLOAT)
      addAll(sidecars.signalFromGrade())
      tables.decodeWarp?.let { add(sidecars.lut1d(it, LINEAR)) }
      add(sidecars.lut1d(tables.curve, LINEAR))
      tables.mix?.let { mix ->
        if (mix.bias == null) {
          add(mixer(mix.rows))
        } else {
          sidecars += mix.sidecar
          add(FilterNode("lut3d", "file" to mix.sidecar.placeholder))
        }
      }
      add(sidecars.lut1d(tables.encodeWarp, LINEAR))
      add(sidecars.lut1d(tables.encode, LINEAR))
      addAll(sidecars.shiftedSignalToGrade(alpha = true))
    }
  return FilterFragment(chain = chain, sidecars = sidecars.distinct())
}

/**
 * A colorchannelmixer that writes each of red, green and blue as its row of [rows] applied to red, green and blue in.
 *
 * [rows] holds three rows of three weights, red first.
 */
@InternalFilmstripApi
public fun mixer(rows: List<DoubleArray>): FilterNode =
  FilterNode(
    "colorchannelmixer",
    MIXER_KEYS.flatMapIndexed { out, keys ->
      keys.mapIndexed { from, key -> FilterArgument(key, rows[out][from].toString()) }
    },
  )

private val MIXER_KEYS = listOf(listOf("rr", "rg", "rb"), listOf("gr", "gg", "gb"), listOf("br", "bg", "bb"))

/**
 * lut1d's sampling that reads the entry nearest its input.
 *
 * A table read this way picks out one entry per sample, so it suits a table with an entry for every sample.
 */
@InternalFilmstripApi
public const val NEAREST: String = "nearest"

/**
 * lut1d's sampling that reads the line between the entries either side of its input.
 *
 * A curve read this way is piecewise linear between its entries.
 */
@InternalFilmstripApi
public const val LINEAR: String = "linear"

/**
 * A geq on planar float RGB that writes [rgb] to the red, green and blue planes, in that order.
 *
 * Each entry is one geq expression, and reads the pixel being written through [PIXEL].
 */
@InternalFilmstripApi
public fun geq(rgb: List<String>): FilterNode = FilterNode("geq", "r" to rgb[0], "g" to rgb[1], "b" to rgb[2])

internal val FLOAT_RGB: String get() = PlaneLanes.OPAQUE.format

private const val GRADE_YUV = "yuv444p10le"

private const val WIDE_YUV = "yuv444p16le"
private const val WIDE_RGB = "gbrp16le"
private const val GRADE_YUVA = "yuva444p10le"
private const val WIDE_YUVA = "yuva444p16le"
private const val WIDE_RGBA = "gbrap16le"
