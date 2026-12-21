package dev.jordond.filmstrip.style

import androidx.compose.runtime.Immutable
import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.color.ArgbColor

/**
 * How burned-in text is drawn.
 *
 * Sizes are fractions of the output frame rather than points, so the same style lands identically
 * in a preview and in an export of any resolution.
 *
 * @property fontSize Cap height as a fraction of the output frame's height, in `0f..1f`.
 * @property resolvedFontFamily The font family to draw with, or null for the platform default.
 *   Filled in when the composition is built and used as-is at export.
 * @property weight How heavy the typeface is.
 * @property color The text's colour. Its alpha is honoured.
 * @property backgroundColor The colour of a plate drawn behind the text, or null for none. Its alpha is honoured.
 * @property alignment How lines are aligned within the text block.
 * @property maxWidth Maximum line width as a fraction of the frame, in `0f..1f`. Text wraps at this
 *   width.
 */
@Immutable
@Poko
public class TextStyle(
  public val fontSize: Float = 0.06f,
  public val resolvedFontFamily: String? = null,
  public val weight: FontWeight = FontWeight.Regular,
  public val color: ArgbColor = ArgbColor.White,
  public val backgroundColor: ArgbColor? = null,
  public val alignment: TextAlignment = TextAlignment.Center,
  public val maxWidth: Float = 0.9f,
) {
  /**
   * A copy whose cap height is [fontSize] of the frame's height.
   */
  public fun withFontSize(fontSize: Float): TextStyle = copy(fontSize = fontSize)

  /**
   * A copy drawn in [resolvedFontFamily], or the platform default when null.
   */
  public fun withResolvedFontFamily(resolvedFontFamily: String?): TextStyle =
    copy(resolvedFontFamily = resolvedFontFamily)

  /**
   * A copy drawn at a different [weight].
   */
  public fun withWeight(weight: FontWeight): TextStyle = copy(weight = weight)

  /**
   * A copy drawn in [color].
   */
  public fun withColor(color: ArgbColor): TextStyle = copy(color = color)

  /**
   * A copy with a plate of [backgroundColor] behind the text, or no plate when null.
   */
  public fun withBackgroundColor(backgroundColor: ArgbColor?): TextStyle = copy(backgroundColor = backgroundColor)

  /**
   * A copy whose lines are aligned by [alignment].
   */
  public fun withAlignment(alignment: TextAlignment): TextStyle = copy(alignment = alignment)

  /**
   * A copy that wraps lines at [maxWidth] of the frame.
   */
  public fun withMaxWidth(maxWidth: Float): TextStyle = copy(maxWidth = maxWidth)

  private fun copy(
    fontSize: Float = this.fontSize,
    resolvedFontFamily: String? = this.resolvedFontFamily,
    weight: FontWeight = this.weight,
    color: ArgbColor = this.color,
    backgroundColor: ArgbColor? = this.backgroundColor,
    alignment: TextAlignment = this.alignment,
    maxWidth: Float = this.maxWidth,
  ): TextStyle = TextStyle(fontSize, resolvedFontFamily, weight, color, backgroundColor, alignment, maxWidth)

  public companion object {
    private const val WHITE = 0xFFFFFFFF.toInt()

    /**
     * White, centred, six percent of frame height.
     */
    public val Default: TextStyle = TextStyle()
  }
}

/**
 * How heavy the typeface is.
 */
public enum class FontWeight {
  Regular,
  Medium,
  Bold,
}

/**
 * How lines are aligned within the text block.
 */
public enum class TextAlignment {
  Start,
  Center,
  End,
}
