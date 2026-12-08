package dev.jordond.filmstrip.media

import dev.jordond.filmstrip.InternalFilmstripApi

/**
 * The shape of one stored pixel as an MP4 or QuickTime `pasp` box states it, [horizontal] units wide for every
 * [vertical] units tall.
 *
 * [ratio] is the width over the height. A box with a zero spacing states no shape, see [pixelAspectOf].
 */
@InternalFilmstripApi
public class PixelAspect(
  public val horizontal: Long,
  public val vertical: Long,
) {
  public val ratio: Float get() = horizontal.toFloat() / vertical
}

internal fun pixelAspectOf(
  horizontal: Long,
  vertical: Long,
): PixelAspect? = if (horizontal == 0L || vertical == 0L) null else PixelAspect(horizontal, vertical)
