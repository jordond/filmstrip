package dev.jordond.filmstrip.effects.filters.internal

internal const val KR = 0.2126
internal const val KB = 0.0722

internal fun lumaOf(
  red: Double,
  green: Double,
  blue: Double,
): Double = KR * red + (1.0 - KR - KB) * green + KB * blue

internal fun smoothstep(
  from: Double,
  to: Double,
  value: Double,
): Double {
  val t = ((value - from) / (to - from)).coerceIn(0.0, 1.0)
  return t * t * (3.0 - 2.0 * t)
}

internal fun glslFloat(value: Double): String {
  val text = value.toString()
  return if (text.contains('.') || text.contains('e') || text.contains('E')) text else "$text.0"
}

internal fun uniformFloat(value: Double): Float = floatArrayOf(value.toFloat())[0]
