package dev.jordond.filmstrip.still

import dev.drewhamilton.poko.Poko

/**
 * What an encoded still should look like.
 *
 * @property format The image format to encode in.
 * @property quality How much of the image a lossy [format] keeps, from 0 to 100. A value outside that range is clamped
 * rather than refused, and [StillFormat.Png] ignores it. It is the still encoder's own scale and has nothing to do with
 * [dev.jordond.filmstrip.export.VideoQuality].
 * @property heightPx The height to encode at, in pixels. The width follows from the frame's aspect. Null keeps the
 * frame's own height, and it is positive otherwise. A height that would scale the frame past the largest still
 * filmstrip encodes is held to that size instead, so an upscale can grow a frame only so far.
 * @throws IllegalArgumentException when [heightPx] is zero or less.
 */
@Poko
public class StillSpec(
  public val format: StillFormat = StillFormat.Jpeg,
  public val quality: Int = DEFAULT_QUALITY,
  public val heightPx: Int? = null,
) {
  init {
    require(heightPx == null || heightPx > 0) { "A still height has to be positive or null, got $heightPx." }
  }

  /**
   * A copy encoded as [format].
   */
  public fun withFormat(format: StillFormat): StillSpec = copy(format = format)

  /**
   * A copy that keeps [quality] of a lossy image, from 0 to 100.
   */
  public fun withQuality(quality: Int): StillSpec = copy(quality = quality)

  /**
   * A copy encoded [heightPx] tall, or at the frame's own height when null.
   */
  public fun withHeightPx(heightPx: Int?): StillSpec = copy(heightPx = heightPx)

  private fun copy(
    format: StillFormat = this.format,
    quality: Int = this.quality,
    heightPx: Int? = this.heightPx,
  ): StillSpec = StillSpec(format, quality, heightPx)
}

private const val DEFAULT_QUALITY = 90
