package dev.jordond.filmstrip.motion

/**
 * How a value is paced between where it starts and where it ends.
 *
 * The curves are quadratic, and every one of them passes through 0 at the start and 1 at the end.
 * What separates them is the middle, so an effect reading this is only paced differently between
 * its two ends.
 */
public enum class Easing {
  /**
   * Constant rate from end to end.
   */
  Linear,

  /**
   * Starts still and accelerates into the end.
   */
  EaseIn,

  /**
   * Starts at speed and decelerates into the end.
   */
  EaseOut,

  /**
   * Accelerates out of the start and decelerates into the end, symmetric about the middle.
   */
  EaseInOut,
  ;

  /**
   * Paces [progress] along this curve.
   *
   * Every backend that draws a paced effect reads its position from here, so the same declaration
   * lands at the same point of its travel whichever engine is drawing.
   *
   * @param progress How far through the travel, clamped to `0f..1f`.
   * @return The eased fraction of the travel, in `0f..1f`.
   */
  public fun paced(progress: Float): Float = paced(progress.toDouble()).toFloat()

  /**
   * Paces [progress] along this curve in double precision.
   *
   * A backend that writes the curve into an expression evaluated in doubles reads its own position from here, so both
   * land on the same figure.
   *
   * @param progress How far through the travel, clamped to `0.0..1.0`.
   * @return The eased fraction of the travel, in `0.0..1.0`.
   */
  public fun paced(progress: Double): Double {
    val t = progress.coerceIn(0.0, 1.0)
    return when (this) {
      Linear -> t
      EaseIn -> t * t
      EaseOut -> t * (2.0 - t)
      EaseInOut -> if (t < HALF) 2.0 * t * t else (FOUR - 2.0 * t) * t - 1.0
    }
  }
}

private const val HALF = 0.5
private const val FOUR = 4.0
