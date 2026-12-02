package dev.jordond.filmstrip.ffmpeg.picture

import dev.jordond.filmstrip.effects.overlay.DecodedPicture
import dev.jordond.filmstrip.effects.overlay.OverlayPictureDecode
import dev.jordond.filmstrip.effects.overlay.OverlayPictureRead
import dev.jordond.filmstrip.effects.overlay.StoredSamples
import dev.jordond.filmstrip.ffmpeg.internal.picture.FfmpegPictureDecoder
import dev.jordond.filmstrip.media.ImageSource
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.types.shouldBeInstanceOf

internal fun decodedBy(
  decoder: FfmpegPictureDecoder,
  bytes: ByteArray,
): DecodedPicture {
  val read = decoder.decode(ImageSource.ofBytes(bytes))
  val why = (read as? OverlayPictureRead.Refused)?.reason ?: (read as? OverlayPictureDecode.Undrawn)?.reason
  return withClue("this ffmpeg decoded nothing: $why") {
    (read as? OverlayPictureRead.Read)?.value.shouldNotBeNull()
  }
}

internal fun texelOf(
  decoded: DecodedPicture,
  x: Int,
  y: Int,
): Int {
  val argb =
    withClue("an eight-bit still decoded deeper") {
      decoded.samples.shouldBeInstanceOf<StoredSamples.Argb>()
    }.argb
  return argb[y * decoded.size.width + x]
}
