package dev.jordond.filmstrip.sample

import dev.jordond.filmstrip.compose.ui.ComposedOverlayDefaults
import kotlin.math.log2
import kotlin.math.pow

public fun sizeStepOf(scale: Float): Float =
  log2(scale.coerceIn(ComposedOverlayDefaults.MIN_SCALE, ComposedOverlayDefaults.MAX_SCALE))

public fun scaleOfStep(step: Float): Float =
  2f.pow(step).coerceIn(ComposedOverlayDefaults.MIN_SCALE, ComposedOverlayDefaults.MAX_SCALE)

public val SIZE_STEPS: ClosedFloatingPointRange<Float> =
  log2(ComposedOverlayDefaults.MIN_SCALE)..log2(ComposedOverlayDefaults.MAX_SCALE)

public fun turnOf(degrees: Float): Float {
  if (degrees in -HALF_TURN..HALF_TURN) return degrees
  val wrapped = degrees.mod(FULL_TURN)
  return if (wrapped > HALF_TURN) wrapped - FULL_TURN else wrapped
}

private const val HALF_TURN = 180f
private const val FULL_TURN = 360f
