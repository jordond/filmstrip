package dev.jordond.filmstrip.media

import androidx.compose.runtime.Immutable

/**
 * A frame rate as an exact fraction of frames per second, like 30, 25/2 or the NTSC 30000/1001.
 *
 * The parts are always held reduced, so `of(60, 2)` and `of(30)` are the same rate and equal. Build one with [of] or
 * [ntsc].
 *
 * @property numerator Frames counted over [denominator] seconds, reduced against it.
 * @property denominator Seconds those frames take, reduced against [numerator].
 */
@Immutable
public class FrameRate private constructor(
  public val numerator: Int,
  public val denominator: Int,
) {
  /**
   * The rate in frames per second, as close as a double gets to it.
   */
  public fun toDouble(): Double = numerator.toDouble() / denominator

  override fun equals(other: Any?): Boolean =
    other is FrameRate && numerator == other.numerator && denominator == other.denominator

  override fun hashCode(): Int = 31 * numerator + denominator

  /**
   * Prints `30 fps` for a whole rate and `30000/1001 fps` for any other.
   */
  override fun toString(): String = if (denominator == 1) "$numerator fps" else "$numerator/$denominator fps"

  public companion object {
    /**
     * Creates the rate of [numerator] frames every [denominator] seconds, reduced.
     *
     * @throws IllegalArgumentException when either part is zero or negative.
     */
    public fun of(
      numerator: Int,
      denominator: Int = 1,
    ): FrameRate {
      require(numerator > 0 && denominator > 0) {
        "A frame rate needs a positive numerator and denominator, and $numerator/$denominator has none."
      }
      val divisor = gcd(numerator, denominator)
      return FrameRate(numerator / divisor, denominator / divisor)
    }

    /**
     * Creates the NTSC rate a thousandth under [nominal], so 30 gives 30000/1001 and 24 gives 24000/1001.
     *
     * @throws IllegalArgumentException when [nominal] is zero or negative, or too large to scale by a thousand.
     */
    public fun ntsc(nominal: Int): FrameRate {
      require(nominal in 1..Int.MAX_VALUE / NTSC_SCALE) {
        "An NTSC rate needs a nominal rate from 1 to ${Int.MAX_VALUE / NTSC_SCALE} fps, got $nominal."
      }
      return of(nominal * NTSC_SCALE, NTSC_SCALE + 1)
    }

    private tailrec fun gcd(
      a: Int,
      b: Int,
    ): Int = if (b == 0) a else gcd(b, a % b)

    private const val NTSC_SCALE = 1000
  }
}
