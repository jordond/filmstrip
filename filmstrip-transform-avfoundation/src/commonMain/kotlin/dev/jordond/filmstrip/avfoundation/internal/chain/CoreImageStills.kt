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

/**
 * The stills a chain draws, opened once each and held for as long as the chain runs.
 *
 * The filter handler is called once per output frame, so a photo opened there would be read
 * hundreds of times over one export. Holding the same `CIImage` is also what lets the context
 * rendering it keep the pixels it already decoded.
 *
 * Read from AVFoundation's render queue, which is never the one a lowering ran on, so the map is
 * held under a lock.
 */
internal class CoreImageStills {
  private val lock = NSLock()

  private val opened = mutableMapOf<Any, CIImage>()

  /**
   * [source] as a Core Image image, a solid as its colour over [size] drawn the way a fill is on [transfer].
   *
   * @throws AvLoweringFailure when a still cannot be opened, since a span with nothing to draw
   *   would otherwise pass the seed's own frame off as the photo.
   */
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

/**
 * What this source is looked up by, which is the buffer itself for encoded bytes.
 *
 * [ImageSource.Bytes] compares and hashes over its whole array, and the lookup runs once per output
 * frame, so keying on the source would walk a multi-megabyte photo for every frame of its span. An
 * array keys on identity, and every span drawing the same photo carries the same buffer.
 */
private fun ImageSource.key(): Any =
  when (val arm = this) {
    is ImageSource.Path -> "path:${arm.path}"
    is ImageSource.Uri -> "uri:${arm.uri}"
    is ImageSource.Bytes -> arm.bytes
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
        color = fillCIColor(arm.color, transfer, alpha = (arm.color ushr ALPHA_SHIFT) / OPAQUE),
      ).imageByCroppingToRect(
        CGRectMake(0.0, 0.0, size.width.toDouble(), size.height.toDouble()),
      )
    }
    is MediaSource.Path, is MediaSource.Uri, is MediaSource.Bytes -> {
      error(NOT_HELD)
    }
  }

/**
 * Opens this source as a Core Image image, or null when nothing here can read it.
 *
 * Nothing is decoded yet. A `CIImage` over a URL or over data is a recipe, and the pixels are read
 * the first time a context renders it. It comes back the way up the file stored it, since the
 * rotation the header asked for is what the clip's span already carries and bakes in.
 */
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
      if (arm.bytes.isEmpty()) {
        null
      } else {
        arm.bytes.usePinned { pinned ->
          CIImage.imageWithData(
            NSData.create(
              bytes = pinned.addressOf(0),
              length =
                arm.bytes.size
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

private const val ALPHA_SHIFT = 24
private const val OPAQUE = 255.0
private const val NOT_HELD = "Only a still or a solid is held for a span."
