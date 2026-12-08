package dev.jordond.filmstrip.avfoundation.internal.chain

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.avfoundation.internal.failure.AvLoweringFailure
import dev.jordond.filmstrip.effects.overlay.StillImage
import dev.jordond.filmstrip.effects.overlay.decodeStillImage
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.describe
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreGraphics.CGRectMake
import platform.CoreImage.CIImage
import platform.Foundation.NSLock

internal class CoreImageStills {
  private val lock = NSLock()

  private val opened = mutableMapOf<Any, CIImage>()

  fun of(
    source: MediaSource,
    size: Size,
    transfer: HdrTransfer?,
    colorSpace: ColorSpace = ColorSpace.Bt709,
  ): CIImage {
    val key = source.key(size, transfer, colorSpace)
    lock.lock()
    try {
      opened[key]?.let { return it }
      val image = source.open(size, transfer, colorSpace)
      opened[key] = image
      return image
    } finally {
      lock.unlock()
    }
  }
}

private fun MediaSource.key(
  size: Size,
  transfer: HdrTransfer?,
  colorSpace: ColorSpace,
): Any =
  when (val arm = this) {
    is MediaSource.Image -> listOf(arm.image.key(), transfer, colorSpace)
    is MediaSource.Solid -> "solid:${arm.color}:$size:$transfer"
    is MediaSource.Path, is MediaSource.Uri, is MediaSource.Bytes -> error(NOT_HELD)
  }

private fun ImageSource.key(): Any =
  when (val arm = this) {
    is ImageSource.Path -> "path:${arm.path}"
    is ImageSource.Uri -> "uri:${arm.uri}"
    is ImageSource.Bytes -> arm.unsafeBytes()
  }

@OptIn(ExperimentalForeignApi::class)
private fun MediaSource.open(
  size: Size,
  transfer: HdrTransfer?,
  colorSpace: ColorSpace,
): CIImage =
  when (val arm = this) {
    is MediaSource.Image -> {
      when (val still = decodeStillImage(arm.image, colorSpace, transfer)) {
        is StillImage.Upright -> {
          still.image
        }
        is StillImage.Refused -> {
          throw AvLoweringFailure(
            FilmstripError.SourceUnreadable(arm.image.describe(), still.message ?: unreadable(arm.image)),
          )
        }
      }
    }
    is MediaSource.Solid -> {
      CIImage(
        color = fillCIColor(arm.color, transfer, alpha = arm.color.alpha / OPAQUE),
      ).imageByCroppingToRect(
        CGRectMake(0.0, 0.0, size.width.toDouble(), size.height.toDouble()),
      )
    }
    is MediaSource.Path, is MediaSource.Uri, is MediaSource.Bytes -> {
      error(NOT_HELD)
    }
  }

private fun unreadable(source: ImageSource): String =
  "${source.describe()} is held on the timeline as a still, and Core Image could not open it. It " +
    "is either missing or in a format this platform does not decode."

private const val OPAQUE = 255.0
private const val NOT_HELD = "Only a still or a solid is held for a span."
