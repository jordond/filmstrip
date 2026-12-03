package dev.jordond.filmstrip.avfoundation.internal.chain

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.avfoundation.internal.failure.AvLoweringFailure
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.describe
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.CoreGraphics.CGRectMake
import platform.CoreImage.CIImage
import platform.Foundation.NSData
import platform.Foundation.NSLock
import platform.Foundation.NSURL
import platform.Foundation.create

internal class CoreImageStills {
  private val lock = NSLock()

  private val opened = mutableMapOf<Any, CIImage>()

  fun of(
    source: MediaSource,
    size: Size,
    transfer: HdrTransfer?,
  ): CIImage {
    val key = source.key(size, transfer)
    lock.lock()
    try {
      opened[key]?.let { return it }
      val image = source.open(size, transfer)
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
): Any =
  when (val arm = this) {
    is MediaSource.Image -> arm.image.key()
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
): CIImage =
  when (val arm = this) {
    is MediaSource.Image -> {
      arm.image.open()
        ?: throw AvLoweringFailure(
          FilmstripError.SourceUnreadable(arm.image.describe(), unreadable(arm.image)),
        )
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

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private fun ImageSource.open(): CIImage? =
  when (val arm = this) {
    is ImageSource.Path -> {
      CIImage.imageWithContentsOfURL(NSURL.fileURLWithPath(arm.path))
    }
    is ImageSource.Uri -> {
      NSURL.URLWithString(arm.uri)?.let { CIImage.imageWithContentsOfURL(it) }
    }
    is ImageSource.Bytes -> {
      if (arm.unsafeBytes().isEmpty()) {
        null
      } else {
        arm.unsafeBytes().usePinned { pinned ->
          CIImage.imageWithData(
            NSData.create(
              bytes = pinned.addressOf(0),
              length =
                arm
                  .unsafeBytes()
                  .size
                  .toULong(),
            ),
          )
        }
      }
    }
  }

private fun unreadable(source: ImageSource): String =
  "${source.describe()} is held on the timeline as a still, and Core Image could not open it. It " +
    "is either missing or in a format this platform does not decode."

private const val OPAQUE = 255.0
private const val NOT_HELD = "Only a still or a solid is held for a span."
