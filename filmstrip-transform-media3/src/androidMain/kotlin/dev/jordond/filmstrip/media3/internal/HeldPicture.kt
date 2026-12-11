package dev.jordond.filmstrip.media3.internal

import android.net.Uri
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip

internal class HeldPicture(
  val uri: Uri,
  val mimeType: String?,
)

internal fun ResolvedClip.picture(): HeldPicture? =
  when (val source = source) {
    is MediaSource.Image -> {
      HeldPicture(source.image.toAndroidUri(stillFormat), stillFormat?.let { "$IMAGE_MIME_PREFIX$it" })
    }
    is MediaSource.Solid -> {
      HeldPicture(solidPngUri(source.color.argb, checkNotNull(info.video).displaySize), PNG_MIME)
    }
    is MediaSource.Path, is MediaSource.Uri, is MediaSource.Bytes -> {
      null
    }
  }

private val ResolvedClip.stillFormat: String?
  get() =
    info.video
      ?.codec
      ?.name
      ?.lowercase()
      ?.takeIf { it.isNotBlank() }

private const val PNG_MIME = GAP_FRAME_MIME
