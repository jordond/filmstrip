package dev.jordond.filmstrip.picture.heif

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.PictureContainer
import dev.jordond.filmstrip.picture.bytes.ByteView
import dev.jordond.filmstrip.picture.bytes.deferring
import dev.jordond.filmstrip.picture.container

/**
 * The id of the primary item of the AVIF or HEIC [bytes], or null when they are not one, are truncated or malformed or
 * name no primary item.
 *
 * It names the item a picture coded as one image is decoded from, the item [heifCodedImages] reads.
 */
@InternalFilmstripApi
public fun heifPrimaryItem(bytes: ByteArray): Long? {
  val picture = ByteView(bytes, bytes.size)
  if (picture.container() != PictureContainer.Heif) return null
  return deferring { picture.metaParts()?.primary }
}

/**
 * The width and height the primary item of the AVIF or HEIC [bytes] stores, its `ispe` before any `clap`, or null
 * when they are not one or the item has no readable extent.
 */
@InternalFilmstripApi
public fun heifPrimaryExtent(bytes: ByteArray): Size? {
  val picture = ByteView(bytes, bytes.size)
  if (picture.container() != PictureContainer.Heif) return null
  return deferring { heifExtent(picture) }
}
