package dev.jordond.filmstrip.color

import kotlin.jvm.JvmInline

/**
 * An encoded sRGB colour with straight alpha, packed as `0xAARRGGBB`.
 *
 * Each channel is an eight-bit code. A [dev.jordond.filmstrip.geometry.Fill.Solid] and a
 * [dev.jordond.filmstrip.media.MediaSource.Solid] ignore alpha, since no output filmstrip writes carries one, while
 * text colours honour it. On an HDR output the colour lands at the light its sRGB code reads as, with white at
 * reference white.
 *
 * @property argb The packed value, alpha in the top byte.
 */
@JvmInline
public value class ArgbColor(
  public val argb: Int,
) {
  /**
   * The alpha code, from `0` for transparent to `255` for opaque.
   */
  public val alpha: Int get() = argb ushr ALPHA_SHIFT and CHANNEL_MASK

  /**
   * The red code, from `0` to `255`.
   */
  public val red: Int get() = argb ushr RED_SHIFT and CHANNEL_MASK

  /**
   * The green code, from `0` to `255`.
   */
  public val green: Int get() = argb ushr GREEN_SHIFT and CHANNEL_MASK

  /**
   * The blue code, from `0` to `255`.
   */
  public val blue: Int get() = argb and CHANNEL_MASK

  /**
   * Prints the colour as `#aarrggbb` in lower case hex, as in `#ff1e90ff`.
   *
   * @return The packed value as eight hex digits.
   */
  override fun toString(): String =
    "#" +
      argb
        .toUInt()
        .toString(HEX)
        .padStart(ARGB_DIGITS, '0')

  public companion object {
    /**
     * Opaque black, `0xFF000000`.
     */
    public val Black: ArgbColor = ArgbColor(0xFF000000)

    /**
     * Opaque white, `0xFFFFFFFF`.
     */
    public val White: ArgbColor = ArgbColor(0xFFFFFFFF)

    /**
     * Fully transparent black, `0x00000000`.
     */
    public val Transparent: ArgbColor = ArgbColor(0)
  }
}

/**
 * Builds an [ArgbColor] from a `0xAARRGGBB` literal.
 *
 * Kotlin types a hex literal with the top bit set as a [Long], so `ArgbColor(0xFF1E90FF)` lands here.
 *
 * @throws IllegalArgumentException when [argb] is outside `0..0xFFFFFFFF`.
 */
public fun ArgbColor(argb: Long): ArgbColor {
  require(argb in 0L..MAX_ARGB) { "An ARGB colour fits in 32 bits, from 0 to 0xFFFFFFFF, not 0x${argb.toString(HEX)}." }
  return ArgbColor(argb.toInt())
}

private const val ALPHA_SHIFT = 24
private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8
private const val CHANNEL_MASK = 0xFF
private const val HEX = 16
private const val ARGB_DIGITS = 8
private const val MAX_ARGB = 0xFFFFFFFFL
