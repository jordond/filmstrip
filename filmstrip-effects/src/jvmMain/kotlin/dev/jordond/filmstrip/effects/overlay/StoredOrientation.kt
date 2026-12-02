package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.picture.PictureContainer
import dev.jordond.filmstrip.picture.PictureCrop
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.picture.croppedSamples
import dev.jordond.filmstrip.picture.orientedSamples
import dev.jordond.filmstrip.picture.pictureContainerOf
import dev.jordond.filmstrip.picture.pictureCropOf
import dev.jordond.filmstrip.picture.pictureOrientationOf

internal fun orientationLeftOf(bytes: ByteArray?): PictureOrientation =
  if (bytes == null || isJpegXl(bytes)) PictureOrientation.Normal else pictureOrientationOf(bytes)

internal fun isJpegXl(bytes: ByteArray): Boolean =
  when (pictureContainerOf(bytes)) {
    PictureContainer.JxlCodestream, PictureContainer.JxlBoxed -> true
    else -> false
  }

internal fun cropLeftOf(bytes: ByteArray?): PictureCrop? = bytes?.let(::pictureCropOf)

internal fun StoredPicture.laidOut(bytes: ByteArray?): StoredRead {
  val crop = cropLeftOf(bytes)
  if (crop != null && !crop.liesWithin(size)) return StoredRead.Undrawn(crop.refusalFor(size))
  return StoredRead.Read(cropped(crop).oriented(orientationLeftOf(bytes)))
}

internal fun StoredPicture.cropped(crop: PictureCrop?): StoredPicture {
  if (crop == null || crop.keepsAll(size)) return this
  val kept =
    when (val stored = samples) {
      is StoredSamples.Argb -> StoredSamples.Argb(croppedSamples(crop, stored.argb, size))
      is StoredSamples.Rgba16 -> StoredSamples.Rgba16(croppedSamples(crop, stored.rgba, size))
    }
  return StoredPicture(kept, crop.size, color, limits)
}

internal fun StoredPicture.oriented(orientation: PictureOrientation): StoredPicture {
  if (orientation == PictureOrientation.Normal) return this
  val shown =
    when (val stored = samples) {
      is StoredSamples.Argb -> StoredSamples.Argb(orientedSamples(orientation, stored.argb, size))
      is StoredSamples.Rgba16 -> StoredSamples.Rgba16(orientedSamples(orientation, stored.rgba, size))
    }
  return StoredPicture(shown, orientation.orientedSize(size), color, limits)
}
