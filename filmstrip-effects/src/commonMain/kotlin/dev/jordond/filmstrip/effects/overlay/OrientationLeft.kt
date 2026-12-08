package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.picture.PictureContainer
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.picture.pictureContainerOf
import dev.jordond.filmstrip.picture.pictureOrientationOf

internal fun orientationLeftOf(bytes: ByteArray?): PictureOrientation =
  if (bytes == null || isJpegXl(bytes)) PictureOrientation.Normal else pictureOrientationOf(bytes)

internal fun isJpegXl(bytes: ByteArray): Boolean =
  when (pictureContainerOf(bytes)) {
    PictureContainer.JxlCodestream, PictureContainer.JxlBoxed -> true
    else -> false
  }
