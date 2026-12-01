package dev.jordond.filmstrip.testing

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.PlatformImage
import dev.jordond.filmstrip.still.StillBytes
import dev.jordond.filmstrip.still.StillFormat
import dev.jordond.filmstrip.still.StillResult
import dev.jordond.filmstrip.thumbnail.ThumbnailResult
import kotlin.time.Duration

/**
 * Makes a rendered frame holding an opaque black picture, for scripting what [FakeFilmstrip] renders.
 *
 * @param at Where in the composition the frame landed.
 * @param widthPx The picture's width, in pixels.
 * @param heightPx The picture's height, in pixels.
 * @param colorSpace The color space the picture is in.
 * @return The frame, which the caller owns and must close.
 */
public fun testFrame(
  at: Duration = Duration.ZERO,
  widthPx: Int = 16,
  heightPx: Int = 9,
  colorSpace: ColorSpace = ColorSpace.Bt709,
): FrameResult.Success = FrameResult.Success(testPlatformImage(widthPx, heightPx), at, colorSpace)

/**
 * Makes an opaque black [PlatformImage] of the size asked for.
 *
 * On Android the picture is a real `Bitmap`, so a host test needs a runtime that has one, such as Robolectric. The
 * stubbed framework a plain host test runs against cannot make it.
 *
 * @param widthPx The picture's width, in pixels.
 * @param heightPx The picture's height, in pixels.
 * @return The image, which the caller owns and must close.
 */
public expect fun testPlatformImage(
  widthPx: Int = 16,
  heightPx: Int = 9,
): PlatformImage

/**
 * Makes a [StillResult.Success] for a 1080p PNG written to the default sink.
 *
 * @param output Where the still was written.
 * @param size The still's size in pixels.
 * @param format The format it was written in.
 * @return The result.
 */
public fun testStill(
  output: MediaSink = testMediaSink("still"),
  size: Size = Size(1920, 1080),
  format: StillFormat = StillFormat.Png,
): StillResult.Success = StillResult.Success(output, size, format)

/**
 * Makes a [StillBytes.Success] holding [bytes] as a 1080p PNG.
 *
 * @param bytes The encoded still.
 * @param size The still's size in pixels.
 * @param format The format the bytes are in.
 * @return The result.
 */
public fun testStillBytes(
  bytes: ByteArray = ByteArray(0),
  size: Size = Size(1920, 1080),
  format: StillFormat = StillFormat.Png,
): StillBytes.Success = StillBytes.Success(bytes, size, format)

/**
 * Makes a thumbnail holding an opaque black picture, for scripting what [FakeFilmstrip] renders.
 *
 * @param presentationTime Where in the composition the thumbnail was taken.
 * @param widthPx The picture's width, in pixels.
 * @param heightPx The picture's height, in pixels.
 * @return The thumbnail, which the caller owns and must close.
 */
public fun testThumbnail(
  presentationTime: Duration = Duration.ZERO,
  widthPx: Int = 16,
  heightPx: Int = 9,
): ThumbnailResult.Success = ThumbnailResult.Success(testPlatformImage(widthPx, heightPx), presentationTime)
