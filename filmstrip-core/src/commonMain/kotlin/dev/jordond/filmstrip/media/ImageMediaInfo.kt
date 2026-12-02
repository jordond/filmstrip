package dev.jordond.filmstrip.media

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.geometry.Size
import kotlin.time.Duration

/**
 * The EXIF orientation of an image stored the same way up as it is shown.
 */
@InternalFilmstripApi
public const val EXIF_ORIENTATION_NORMAL: Int = 1

/**
 * What a still image is, as a [MediaInfo] anything that reads a source can take.
 *
 * The track is a video track, because a video track is what the still contributes to the output.
 * Its codec kind is [CodecKind.Other], which is what refuses a copy of pixels no muxer can carry
 * and so puts an image clip on the transcode path.
 *
 * @param codedSize The stored pixel bounds, before [exifOrientation] is applied.
 * @param exifOrientation The EXIF orientation tag, or [EXIF_ORIENTATION_NORMAL] when the image
 *   carries none and when the platform already resolved it during the read.
 * @param format The platform's own spelling of the still format, such as `jpeg`, or empty when it
 *   named none.
 * @param duration How long the still is held.
 * @param hasAlpha Whether the still carries transparent pixels.
 */
@InternalFilmstripApi
public fun imageMediaInfoOf(
  codedSize: Size,
  exifOrientation: Int,
  format: String,
  duration: Duration,
  hasAlpha: Boolean = false,
): MediaInfo {
  val rotation = imageRotationOf(exifOrientation)

  return MediaInfo(
    duration = duration,
    video =
      VideoTrackInfo(
        codedSize = codedSize,
        displaySize = displaySizeOf(codedSize, rotation, SQUARE),
        rotationDegrees = rotation,
        pixelAspectRatio = SQUARE,
        frameRate = null,
        codec = TrackCodec(name = format, kind = CodecKind.Other),
        bitDepth = null,
        colorSpace = ColorSpace.Bt709,
        hdrTransfer = null,
        bitrate = null,
        hasAlpha = hasAlpha,
      ),
    audioTracks = emptyList(),
    isExportable = true,
  )
}

internal fun imageRotationOf(exifOrientation: Int): Int =
  when (exifOrientation) {
    EXIF_ORIENTATION_NORMAL, ORIENTATION_FLIP_HORIZONTAL -> 0
    ORIENTATION_ROTATE_180, ORIENTATION_FLIP_VERTICAL -> HALF_TURN
    ORIENTATION_TRANSPOSE, ORIENTATION_ROTATE_90 -> QUARTER_TURN
    ORIENTATION_TRANSVERSE, ORIENTATION_ROTATE_270 -> THREE_QUARTER_TURN
    else -> 0
  }

private const val ORIENTATION_FLIP_HORIZONTAL = 2
private const val ORIENTATION_ROTATE_180 = 3
private const val ORIENTATION_FLIP_VERTICAL = 4
private const val ORIENTATION_TRANSPOSE = 5
private const val ORIENTATION_ROTATE_90 = 6
private const val ORIENTATION_TRANSVERSE = 7
private const val ORIENTATION_ROTATE_270 = 8

private const val QUARTER_TURN = 90
private const val HALF_TURN = 180
private const val THREE_QUARTER_TURN = 270

private const val SQUARE = 1f
