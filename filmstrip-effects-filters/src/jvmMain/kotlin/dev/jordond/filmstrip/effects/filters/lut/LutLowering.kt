package dev.jordond.filmstrip.effects.filters.lut

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.Sidecar
import dev.jordond.filmstrip.effects.RgbRoundTrip
import kotlin.math.roundToLong

@OptIn(InternalFilmstripApi::class)
internal fun lutFragment(lut: Lut): FilterFragment {
  val sidecar = Sidecar(cubeText(lut.table.blended(lut.intensity), LUT3D_ROUNDING).encodeToByteArray(), "cube")
  return FilterFragment(
    chain =
      RgbRoundTrip.opening() + RgbRoundTrip.toRgb() +
        FilterNode("lut3d", "file" to sidecar.placeholder, "interp" to "trilinear") +
        RgbRoundTrip.toCodes(),
    sidecars = listOf(sidecar),
  )
}

internal fun cubeText(
  table: CubeLut,
  bias: Double = 0.0,
): String =
  buildString(table.entries.size * NUMBER_CHARS + HEADER_CHARS) {
    append("LUT_3D_SIZE ").append(table.size).append('\n')
    table.entries.forEachIndexed { index, entry ->
      appendFixed(entry + bias)
      append(if ((index + 1) % CHANNELS == 0) '\n' else ' ')
    }
  }

private fun StringBuilder.appendFixed(entry: Double) {
  val scaled = (entry * FIXED_SCALE).roundToLong()
  append(scaled / FIXED_SCALE).append('.')
  val fraction = (scaled % FIXED_SCALE).toString()
  repeat(FIXED_DIGITS - fraction.length) { append('0') }
  append(fraction)
}

internal const val LUT3D_ROUNDING = 0.5 / 255.0

private const val FIXED_DIGITS = 7
private const val FIXED_SCALE = 10_000_000L
private const val NUMBER_CHARS = 10
private const val HEADER_CHARS = 32
