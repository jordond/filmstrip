package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.color.PictureColor
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.picture.animated.AnimatedCopies
import dev.jordond.filmstrip.picture.animated.AnimatedPicture
import dev.jordond.filmstrip.picture.animated.AnimatedRead
import dev.jordond.filmstrip.picture.animated.AtlasGrid
import dev.jordond.filmstrip.picture.animated.animatedPeakRefusal
import dev.jordond.filmstrip.picture.animated.animatedPictureOf
import dev.jordond.filmstrip.picture.animated.atlasGrid
import dev.jordond.filmstrip.picture.pictureColor

internal sealed interface AnimatedFlipbookRead {
  data object Still : AnimatedFlipbookRead

  class Drawn(
    val picture: AnimatedPicture,
    val grid: AtlasGrid,
    val flipbook: Flipbook,
    val color: PictureColor?,
  ) : AnimatedFlipbookRead

  class Refused(
    val message: String,
  ) : AnimatedFlipbookRead
}

internal fun animatedRead(
  bytes: ByteArray,
  held: AnimatedCopies,
  sheet: Boolean = false,
  maxSide: Int? = null,
  ceiling: Long = PICTURE_PEAK_CEILING,
): AnimatedFlipbookRead {
  val picture =
    when (val read = animatedPictureOf(bytes, ceiling)) {
      AnimatedRead.Still -> return AnimatedFlipbookRead.Still
      is AnimatedRead.Refused -> return AnimatedFlipbookRead.Refused(read.message)
      is AnimatedRead.Animated -> read.picture
    }
  animatedPeakRefusal(picture, held, ceiling, bytes.size.toLong())?.let { return AnimatedFlipbookRead.Refused(it) }
  val grid =
    atlasGrid(picture.frames.size, picture.shown, null)
      ?: return AnimatedFlipbookRead.Refused(animatedAtlasTooWide(picture.frames.size, maxSide))
  val drawn = AnimatedFlipbookRead.Drawn(picture, grid, grid.flipbook(picture.timeline), pictureColor(bytes))
  return drawn.refusalFor(sheet, maxSide)?.let { AnimatedFlipbookRead.Refused(it) } ?: drawn
}

internal fun AnimatedFlipbookRead.Drawn.refusalFor(
  sheet: Boolean,
  maxSide: Int?,
): String? =
  when {
    sheet -> SHEET_ON_ANIMATED
    atlasGrid(grid.cells.size, grid.cell, maxSide) == null -> animatedAtlasTooWide(grid.cells.size, maxSide)
    else -> null
  }

internal const val SHEET_ON_ANIMATED: String =
  "A sprite sheet cannot be laid over an animated picture, since the picture already plays its own frames. Drop the " +
    "sheet or give the overlay a still picture."

internal fun animatedAtlasTooWide(
  frameCount: Int,
  maxSide: Int?,
): String =
  "The $frameCount frames of this animated picture do not fit one atlas whose longest side is ${maxSide ?: "unset"} " +
    "pixels. Use fewer frames or a smaller picture."

/**
 * Why an animated picture cannot be drawn when the composition resolved no frame rate to count its frames on.
 */
@InternalFilmstripApi
public const val ANIMATED_NO_GRID: String =
  "An animated picture is drawn one frame per output frame, and this composition resolved no frame rate to count " +
    "them on. Give the export a frame rate."

/**
 * Why an animated picture cannot be drawn when the span it is sampled over has no end, for a backend that samples
 * every output frame ahead of drawing.
 */
@InternalFilmstripApi
public const val ANIMATED_NO_END: String =
  "An animated picture is drawn one frame per output frame, so it needs the span it is drawn over to end. Give the " +
    "composition an end, or give the overlay a visible range that ends."
