package dev.jordond.filmstrip.ffmpeg.support

import dev.jordond.filmstrip.effects.filters.film.Film
import dev.jordond.filmstrip.effects.filters.film.FilmParams
import dev.jordond.filmstrip.effects.filters.film.FilmSignal
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeLessThan
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

internal const val FILM_READ_SLOT = 12

internal const val FILM_LUMA_CODES = 1.5
internal const val FILM_CHROMA_CODES = 1.5

private const val EDGE_MARGIN = 6

internal class FilmRead(
  val label: String,
  val miss: Double,
  val limit: Double,
)

internal fun filmReads(
  frame: Yuv420Frame,
  plain: Yuv420Frame,
  film: Film,
  extra: List<Pair<Int, Int>> = emptyList(),
  tick: Int = filmReadTick(),
): List<FilmRead> {
  val width = frame.width
  val height = frame.height
  val params = FilmParams.of(film)
  val offset = FilmSignal.weaveAt(params.seed, tick, params.weave)
  val moved = { x: Int, y: Int -> plain.rgbBetween(x + offset[0] * width, y + offset[1] * height) }
  val glow = if (params.halationGain > 0.0) FilmSignal.halationGlow(width, height, moved) else null
  val points = readPointsOf(width, height) + extra
  val pixel = { x: Int, y: Int ->
    val codes = moved(x, y)
    planeCodesOf(
      FilmSignal.pixelAt(
        codes[0],
        codes[1],
        codes[2],
        glow?.at(x, y) ?: doubleArrayOf(0.0, 0.0, 0.0),
        FilmSignal.grainCell(x, y, width, height),
        tick,
        params,
        (x + HALF) / width,
        (y + HALF) / height,
        width.toDouble() / height,
      ),
    )
  }
  return planeReads(frame, points, FILM_LUMA_CODES, FILM_CHROMA_CODES, pixel)
}

internal fun planeReads(
  frame: Yuv420Frame,
  points: List<Pair<Int, Int>>,
  lumaLimit: Double,
  chromaLimit: Double,
  pixel: (x: Int, y: Int) -> DoubleArray,
): List<FilmRead> =
  points.flatMap { (x, y) ->
    val block = listOf(0 to 0, 1 to 0, 0 to 1, 1 to 1).map { (dx, dy) -> pixel(x / 2 * 2 + dx, y / 2 * 2 + dy) }
    val own = pixel(x, y)
    val wanted = DoubleArray(PLANES.size) { plane -> if (plane == 0) own[0] else block.sumOf { it[plane] } / 4 }
    val read = frame.planeCodesAt(x, y)
    PLANES.indices.map { plane ->
      FilmRead(
        "row $y column $x ${PLANES[plane]} of ${frame.width}x${frame.height} read ${read[plane]} against " +
          "${wanted[plane]}",
        abs(read[plane] - wanted[plane]),
        if (plane == 0) lumaLimit else chromaLimit,
      )
    }
  }

internal fun readPointsOf(
  width: Int,
  height: Int,
  margin: Int = EDGE_MARGIN,
): List<Pair<Int, Int>> {
  val columns = listOf(2, width / 4, width / 2 - margin, width / 2 + margin, 3 * width / 4, width - 3)
  return listOf(2, height / 3, height / 2, height - 3).flatMap { y -> columns.map { x -> x to y } }
}

internal fun assertFilmLanded(
  frame: Yuv420Frame,
  plain: Yuv420Frame,
  film: Film,
  extra: List<Pair<Int, Int>> = emptyList(),
  tick: Int = filmReadTick(),
) = filmReads(frame, plain, film, extra, tick).forEach { read ->
  withClue(read.label) { read.miss shouldBeLessThan read.limit }
}

internal fun filmReadTick(): Int = FilmSignal.grainTickAt(FILM_READ_SLOT.toDouble() / FILTER_RATE)

private fun Yuv420Frame.rgbBetween(
  x: Double,
  y: Double,
): DoubleArray {
  val left = floor(x).toInt()
  val top = floor(y).toInt()
  val fx = x - left
  val fy = y - top
  val at = { tx: Int, ty: Int -> gbrapAt(tx.coerceIn(0, width - 1), ty.coerceIn(0, height - 1)) }
  val near = at(left, top).zip(at(left + 1, top)) { a, b -> a + (b - a) * fx }
  val far = at(left, top + 1).zip(at(left + 1, top + 1)) { a, b -> a + (b - a) * fx }
  return DoubleArray(near.size) { near[it] + (far[it] - near[it]) * fy }
}

private const val HALF = 0.5

internal fun planeCodesOf(rgb: DoubleArray): DoubleArray {
  val (y, cb, cr) = yccOf(rgb)
  return doubleArrayOf(
    VHS_LUMA_BLACK + VHS_LUMA_SPAN * y,
    VHS_CHROMA_ZERO + VHS_CHROMA_SPAN * cb,
    VHS_CHROMA_ZERO + VHS_CHROMA_SPAN * cr,
  )
}

internal fun Yuv420Frame.planeCodesAt(
  x: Int,
  y: Int,
): DoubleArray = doubleArrayOf(luma(x, y).toDouble(), cb(x / 2, y / 2).toDouble(), cr(x / 2, y / 2).toDouble())

internal fun Yuv420Frame.rgbAt(
  x: Int,
  y: Int,
): DoubleArray {
  val (lumaCode, cbCode, crCode) = planeCodesAt(x, y)
  val luma = (lumaCode - VHS_LUMA_BLACK) / VHS_LUMA_SPAN
  val red = luma + 2.0 * (1.0 - VHS_KR) * (crCode - VHS_CHROMA_ZERO) / VHS_CHROMA_SPAN
  val blue = luma + 2.0 * (1.0 - VHS_KB) * (cbCode - VHS_CHROMA_ZERO) / VHS_CHROMA_SPAN
  return doubleArrayOf(red, (luma - VHS_KR * red - VHS_KB * blue) / (1.0 - VHS_KR - VHS_KB), blue)
}

internal fun Yuv420Frame.gbrapAt(
  x: Int,
  y: Int,
): DoubleArray {
  val exact = rgbAt(x, y)
  return DoubleArray(exact.size) { (exact[it] * TOP_CODE).roundToInt().coerceIn(0, TOP_CODE) / TOP_CODE.toDouble() }
}

private const val TOP_CODE = 255

private val PLANES = listOf("luma", "Cb", "Cr")
